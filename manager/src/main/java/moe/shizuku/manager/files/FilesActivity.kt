package moe.shizuku.manager.files

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.getValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.sd.Card
import moe.shizuku.manager.sd.CardNames
import moe.shizuku.manager.sd.Device
import moe.shizuku.manager.sd.Space
import moe.shizuku.manager.sd.TribridTheme

enum class Sort(val label: String) { NAME("Name"), DATE("Newest first"), SIZE("Largest first") }
data class Clip(val op: Op, val paths: List<String>)

data class FilesState(
    /** null = the list of storages. */
    val path: String? = null,
    val query: String? = null,
    val entries: List<Entry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val selected: Set<String> = emptySet(),
    val clip: Clip? = null,
    /** Folder that is getting an automatic move, while the user looks for the destination. */
    val autoFrom: String? = null,
    /** Names already present where the user wants to paste. */
    val conflicts: List<String> = emptyList(),
    val sort: Sort = Sort.NAME,
    val hidden: Boolean = false,
    val phone: Space? = null,
    val cards: List<Card> = emptyList(),
    val message: String? = null,
    /** File to scroll to and highlight, when another screen pointed at it. */
    val focus: String? = null,
) {
    val rootName get() = path?.let { p -> volumeOf(p)?.let { v -> cards.firstOrNull { it.path == v }?.name ?: "Phone" } }
}

class FilesViewModel(app: Application) : AndroidViewModel(app) {
    private val device = Device(app)
    private val prefs = ShizukuSettings.getPreferences()
    private val _state = MutableStateFlow(FilesState(
        sort = Sort.entries.getOrElse(prefs.getInt("files_sort", 0)) { Sort.NAME }, hidden = prefs.getBoolean("files_hidden", false)))
    val state = _state.asStateFlow()
    private var loading: Job? = null
    private var raw: List<Entry> = emptyList()

    init {
        viewModelScope.launch {
            var running = false
            Files.job.collect { p ->
                if (running && p?.running != true) reload()
                running = p?.running == true
            }
        }
    }

    /** Folders to return to. A null entry is the list of storages. */
    private val past = ArrayDeque<String?>()

    /** The first folder when another screen opened this one: going back from there leaves. */
    fun start(path: String, focus: String?) {
        past.clear()
        show(path, focus)
    }

    fun go(path: String?) {
        if (path == null) past.clear() else past.addLast(_state.value.path)
        show(path)
    }

    private fun show(path: String?, focus: String? = null) {
        _state.update { it.copy(path = path, query = null, entries = emptyList(), selected = emptySet(), error = null, focus = focus) }
        raw = emptyList()
        reload()
    }

    /** Returns false when there is nowhere further back to go. */
    fun back(): Boolean {
        val s = _state.value
        when {
            s.selected.isNotEmpty() -> _state.update { it.copy(selected = emptySet()) }
            s.query != null -> show(s.path)
            past.isEmpty() -> return false
            else -> show(past.removeLast())
        }
        return true
    }

    fun search(query: String?) {
        _state.update { it.copy(query = query, selected = emptySet()) }
        reload()
    }

    fun reload() {
        loading?.cancel()
        val s = _state.value
        loading = viewModelScope.launch(Dispatchers.IO) {
            if (s.path == null || s.cards.isEmpty()) {
                val phone = device.space(Environment.getExternalStorageDirectory().path)
                val cards = device.cards()
                _state.update { it.copy(phone = phone, cards = cards) }
            }
            val path = s.path ?: return@launch
            _state.update { it.copy(loading = true) }
            val result = runCatching { if (s.query?.isBlank() == true) emptyList() else Files.list(path, s.query) }
            if (_state.value.path != path || _state.value.query != s.query) return@launch
            raw = result.getOrDefault(emptyList())
            _state.update {
                it.copy(loading = false, entries = arrange(raw, it), selected = it.selected intersect raw.mapTo(HashSet()) { e -> e.path },
                    error = result.exceptionOrNull()?.let { e -> e.message ?: "Couldn't read this folder" })
            }
        }
    }

    private fun arrange(list: List<Entry>, s: FilesState): List<Entry> {
        val order: Comparator<Entry> = when (s.sort) {
            Sort.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            Sort.DATE -> compareByDescending { it.time }
            Sort.SIZE -> compareByDescending { it.size }
        }
        return list.filter { s.hidden || !it.name.startsWith(".") || it.path == s.focus }.sortedWith(compareByDescending<Entry> { it.folder }.then(order))
    }

    fun view(sort: Sort = _state.value.sort, hidden: Boolean = _state.value.hidden) {
        prefs.edit().putInt("files_sort", sort.ordinal).putBoolean("files_hidden", hidden).apply()
        _state.update { it.copy(sort = sort, hidden = hidden) }
        _state.update { it.copy(entries = arrange(raw, it)) }
    }

    fun toggle(path: String) = _state.update { it.copy(selected = if (path in it.selected) it.selected - path else it.selected + path) }
    fun selectAll() = _state.update { it.copy(selected = it.entries.mapTo(HashSet()) { e -> e.path }) }
    fun pick(op: Op) = _state.update { it.copy(clip = Clip(op, it.selected.toList()), selected = emptySet()) }
    fun autoFrom(path: String?) = _state.update { it.copy(autoFrom = path, clip = null) }

    fun autoTo(done: () -> Unit) {
        val s = _state.value
        val problem = AutoMove.add(getApplication(), s.autoFrom ?: return, s.path ?: return, Kind.MEDIA)
        if (problem == null) { autoFrom(null); done() } else say(problem)
    }

    fun dropClip() = _state.update { it.copy(clip = null, conflicts = emptyList()) }
    fun shown() = _state.update { it.copy(message = null) }
    private fun say(text: String?) { if (text != null) _state.update { it.copy(message = text) } }

    fun paste(choice: Conflict? = null) {
        val s = _state.value
        val clip = s.clip ?: return
        val to = s.path ?: return
        act {
            if (choice == null) {
                val here = Files.list(to).mapTo(HashSet()) { it.name.lowercase() }
                val clash = clip.paths.filter { it.substringBeforeLast('/') != to }.map { it.substringAfterLast('/') }.filter { it.lowercase() in here }
                if (clash.isNotEmpty()) { _state.update { it.copy(conflicts = clash) }; return@act null }
            }
            _state.update { it.copy(conflicts = emptyList()) }
            Files.start(clip.op, clip.paths, to, choice ?: Conflict.KEEP_BOTH).also { if (it == null) _state.update { st -> st.copy(clip = null) } }
        }
    }

    fun delete() {
        val paths = _state.value.selected.toList()
        act { Files.start(Op.DELETE, paths, null, Conflict.SKIP).also { if (it == null) _state.update { s -> s.copy(selected = emptySet()) } } }
    }

    fun rename(path: String, name: String) = act {
        Files.rename(path, name).also { if (it == null) { _state.update { s -> s.copy(selected = emptySet()) }; reload() } }
    }

    fun makeFolder(name: String) = act { Files.makeFolder(_state.value.path!!, name).also { if (it == null) reload() } }

    fun nameCard(uuid: String, name: String) { CardNames.set(uuid, name); reload() }

    /** Runs [block] and shows what it returns, if anything, as a message. */
    private fun act(block: suspend () -> String?) {
        viewModelScope.launch { say(withContext(Dispatchers.IO) { runCatching { block() }.getOrElse { it.message ?: "That didn't work" } }) }
    }
}

class FilesActivity : ComponentActivity() {
    private val vm: FilesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) intent.getStringExtra(PATH)?.let { vm.start(it, intent.getStringExtra(FOCUS)) }
        setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            val job by Files.job.collectAsStateWithLifecycle()
            BackHandler { if (!vm.back()) finish() }
            TribridTheme { FilesScreen(s, job, vm, ::open, ::share, ::allow, { if (!vm.back()) finish() }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(PATH)?.let { vm.start(it, intent.getStringExtra(FOCUS)) }
    }

    override fun onResume() {
        super.onResume()
        vm.reload()
    }

    private fun open(e: Entry) {
        val uri = FilesProvider.uri(e.path)
        fun view(type: String) = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view(FilesProvider.mimeOf(e.path)))
        } catch (_: ActivityNotFoundException) {
            runCatching { startActivity(Intent.createChooser(view("*/*"), null)) }
                .onFailure { Toast.makeText(this, "No app can open this", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun share(paths: List<String>) {
        val uris = ArrayList(paths.map(FilesProvider::uri))
        val types = paths.map(FilesProvider::mimeOf).distinct()
        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
            .setType(types.singleOrNull() ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.size == 1) send.putExtra(Intent.EXTRA_STREAM, uris[0]) else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        runCatching { startActivity(Intent.createChooser(send, null)) }
    }

    companion object {
        const val PATH = "path"
        const val FOCUS = "focus"
    }

    /** Only needed to use Files while the service is off. */
    private fun allow() {
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
    }
}
