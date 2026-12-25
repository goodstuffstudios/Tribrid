@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package moe.shizuku.manager.files

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.Card
import moe.shizuku.manager.sd.Space

private sealed interface Ask {
    data object NewFolder : Ask
    data object Delete : Ask
    data class Rename(val path: String) : Ask
    data class NameCard(val card: Card) : Ask
}

@Composable
fun FilesScreen(
    s: FilesState, job: Progress?, vm: FilesViewModel, open: (Entry) -> Unit, share: (List<String>) -> Unit, allow: () -> Unit, back: () -> Unit,
) {
    var ask by remember { mutableStateOf<Ask?>(null) }
    var menu by remember { mutableStateOf(false) }
    val lists = remember { HashMap<String?, LazyListState>() }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.message) { s.message?.let { snack.showSnackbar(it); vm.shown() } }
    val picking = s.selected.isNotEmpty()

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            if (picking) "${s.selected.size} selected" else s.path?.takeIf { volumeOf(it) != it }?.substringAfterLast('/') ?: s.rootName ?: "Files",
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
                    actions = {
                        if (picking) TextButton(onClick = vm::selectAll) { Text("All") }
                        else if (s.path != null) {
                            TextButton(onClick = { vm.search(if (s.query == null) "" else null) }) { Text(if (s.query == null) "Search" else "Close") }
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more_24), "More") }
                                DropdownMenu(menu, { menu = false }) {
                                    fun close(block: () -> Unit): () -> Unit = { menu = false; block() }
                                    DropdownMenuItem({ Text("New folder") }, close { ask = Ask.NewFolder })
                                    DropdownMenuItem({ Text("Move from here automatically") }, close { vm.autoFrom(s.path) })
                                    HorizontalDivider()
                                    for (sort in Sort.entries) DropdownMenuItem(
                                        { Text(sort.label, fontWeight = if (sort == s.sort) FontWeight.Bold else null) }, close { vm.view(sort = sort) })
                                    HorizontalDivider()
                                    DropdownMenuItem({ Text(if (s.hidden) "Hide hidden files" else "Show hidden files") }, close { vm.view(hidden = !s.hidden) })
                                }
                            }
                        }
                    },
                )
                if (s.path != null && s.query == null) Crumbs(s, vm::go)
                if (s.query != null) OutlinedTextField(
                    s.query, vm::search, Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp),
                    label = { Text("Search in this folder and below") }, singleLine = true,
                )
                if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            Column {
                job?.let { JobBar(it, last = !picking && s.clip == null && s.autoFrom == null) }
                if (picking) Actions(s, vm, share, { ask = it })
                else if (s.autoFrom != null) AutoBar(s, vm)
                else s.clip?.let { PasteBar(it, s, vm) }
            }
        },
    ) { pad ->
        val state = lists.getOrPut(s.path) { LazyListState() }
        val focusAt = remember(s.focus, s.entries) { s.entries.indexOfFirst { it.path == s.focus } }
        LaunchedEffect(s.focus, focusAt >= 0) { if (focusAt >= 0) state.scrollToItem((focusAt - 2).coerceAtLeast(0)) }
        LazyColumn(Modifier.fillMaxSize().padding(pad), state = state, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp)) {
            if (s.path == null) {
                item("phone") { Place("Phone", R.drawable.ic_phone_24, s.phone, null, null) { vm.go("/storage/emulated/0") } }
                items(s.cards, key = { it.uuid }) { card ->
                    Place(card.name, R.drawable.ic_sd_card_24, card.space,
                        if (card.holdsApps) "Your moved apps are kept here" else null, { ask = Ask.NameCard(card) }) { vm.go(card.path) }
                }
                item("auto") {
                    val c = LocalContext.current
                    TextButton(onClick = { c.startActivity(Intent(c, AutoMoveActivity::class.java)) }) { Text("Automatic moves") }
                }
                if (s.cards.size > 1) item("note") {
                    Text("These are partitions of the same card. If the card fails, all of them are lost.",
                        Modifier.padding(8.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                if (s.error != null) item("error") {
                    Column(Modifier.padding(8.dp, 24.dp)) {
                        Text(s.error, style = MaterialTheme.typography.titleMedium)
                        if ("service" in s.error) {
                            Text("Or let Files work without it. App folders in Android/data stay closed then.",
                                Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = allow) { Text("Allow file access") }
                        }
                    }
                }
                else if (!s.loading && s.entries.isEmpty()) item("empty") {
                    Text(if (s.query.isNullOrBlank()) if (s.query == null) "Empty folder" else "Type part of a name" else "Nothing found",
                        Modifier.padding(8.dp, 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(s.entries, key = { it.path }) { e ->
                    Row(e, e.path in s.selected, e.path == s.focus, if (s.query != null) e.path.substringBeforeLast('/').removePrefix(s.path).ifEmpty { null } else null,
                        { if (picking) vm.toggle(e.path) else if (e.folder) vm.go(e.path) else open(e) }, { vm.toggle(e.path) })
                }
            }
        }
    }

    when (val a = ask) {
        null -> {}
        Ask.NewFolder -> NameDialog("New folder", "", "Create", { ask = null }) { vm.makeFolder(it) }
        is Ask.Rename -> NameDialog("Rename", a.path.substringAfterLast('/'), "Rename", { ask = null }) { vm.rename(a.path, it) }
        is Ask.NameCard -> NameDialog("Name for ${a.card.uuid}", a.card.name, "Save", { ask = null }) { vm.nameCard(a.card.uuid, it) }
        Ask.Delete -> {
            val count = s.selected.size
            AlertDialog(
                onDismissRequest = { ask = null },
                title = { Text(if (count == 1) "Delete ${s.selected.first().substringAfterLast('/')}?" else "Delete $count items?") },
                text = { Text("Folders are deleted with everything in them. This can't be undone.") },
                confirmButton = { TextButton(onClick = { ask = null; vm.delete() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
            )
        }
    }
    if (s.conflicts.isNotEmpty()) AlertDialog(
        onDismissRequest = vm::dropClip,
        title = { Text(if (s.conflicts.size == 1) "${s.conflicts[0]} is already here" else "${s.conflicts.size} items are already here") },
        text = { Text("Replace overwrites files with the same name. Skip leaves them alone.") },
        confirmButton = {
            Row {
                TextButton(onClick = { vm.paste(Conflict.SKIP) }) { Text("Skip") }
                TextButton(onClick = { vm.paste(Conflict.REPLACE) }) { Text("Replace") }
                TextButton(onClick = { vm.paste(Conflict.KEEP_BOTH) }) { Text("Keep both") }
            }
        },
    )
}

@Composable
private fun Crumbs(s: FilesState, go: (String?) -> Unit) {
    val root = volumeOf(s.path!!) ?: return
    val scroll = rememberScrollState()
    LaunchedEffect(s.path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.horizontalScroll(scroll).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { go(null) }) { Text("Files") }
        var at = root
        val steps = listOf((s.rootName ?: "") to root) +
            s.path.removePrefix(root).split('/').filter { it.isNotEmpty() }.map { at += "/$it"; it to at }
        for ((name, path) in steps) {
            Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { if (path != s.path) go(path) }) { Text(name) }
        }
    }
}

@Composable
private fun Place(name: String, icon: Int, space: Space?, note: String?, rename: (() -> Unit)?, open: () -> Unit) {
    val c = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(onClick = open, Modifier.padding(vertical = 6.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(20.dp, 16.dp, 8.dp, 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, tint = if (rename == null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (space != null) Text("${Formatter.formatShortFileSize(c, space.free)} free of ${Formatter.formatShortFileSize(c, space.total)}", color = muted)
                if (note != null) Text(note, color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (rename != null) TextButton(onClick = rename) { Text("Rename") }
        }
    }
}

@Composable
private fun Row(e: Entry, selected: Boolean, focused: Boolean, where: String?, tap: () -> Unit, hold: () -> Unit) {
    val c = LocalContext.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(when {
                selected -> MaterialTheme.colorScheme.primaryContainer
                focused -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.background
            })
            .combinedClickable(onLongClick = hold, onClick = tap).padding(8.dp, 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = hold), contentAlignment = Alignment.Center) { Thumb(e) }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val date = DateUtils.formatDateTime(c, e.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_YEAR)
            Text(where ?: if (e.folder) date else "${Formatter.formatShortFileSize(c, e.size)}, $date",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val thumbs = object : LruCache<String, Bitmap>(12 shl 20) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
private val decoding = Semaphore(3)

@Composable
private fun Thumb(e: Entry) {
    val key = "${e.path}|${e.time}"
    val picture = !e.folder && FilesProvider.mimeOf(e.path).startsWith("image/")
    val image by produceState(thumbs.get(key), key) {
        if (picture && value == null) value = withContext(Dispatchers.IO) {
            decoding.withPermit { runCatching { decode(e.path) }.getOrNull()?.also { thumbs.put(key, it) } }
        }
    }
    image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Icon(
        painterResource(if (e.folder) R.drawable.ic_folder_24 else R.drawable.ic_file_24), null,
        tint = if (e.folder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private suspend fun decode(path: String): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    Files.open(path).use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, o) }
    o.inSampleSize = maxOf(1, Integer.highestOneBit(maxOf(1, minOf(o.outWidth, o.outHeight) / 120)))
    o.inJustDecodeBounds = false
    return Files.open(path).use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, o) }
}

@Composable
private fun Actions(s: FilesState, vm: FilesViewModel, share: (List<String>) -> Unit, ask: (Ask) -> Unit) {
    val anyFolder = s.entries.any { it.folder && it.path in s.selected }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(8.dp, 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { vm.pick(Op.COPY) }) { Text("Copy") }
            TextButton(onClick = { vm.pick(Op.MOVE) }) { Text("Move") }
            if (!anyFolder) TextButton(onClick = { share(s.selected.toList()) }) { Text("Share") }
            if (s.selected.size == 1) TextButton(onClick = { ask(Ask.Rename(s.selected.first())) }) { Text("Rename") }
            TextButton(onClick = { ask(Ask.Delete) }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun PasteBar(clip: Clip, s: FilesState, vm: FilesViewModel) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val what = if (clip.paths.size == 1) clip.paths[0].substringAfterLast('/') else "${clip.paths.size} items"
            Text(if (s.path == null) "Open the folder to put $what in" else what, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = vm::dropClip) { Text("Cancel") }
            if (s.path != null) Button(onClick = { vm.paste() }) { Text(if (clip.op == Op.COPY) "Copy here" else "Move here") }
        }
    }
}

@Composable
private fun AutoBar(s: FilesState, vm: FilesViewModel) {
    val c = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Open the folder that ${s.autoFrom!!.substringAfterLast('/')} should empty into", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { vm.autoFrom(null) }) { Text("Cancel") }
            if (s.path != null && s.path != s.autoFrom) Button(onClick = { vm.autoTo { c.startActivity(Intent(c, AutoMoveActivity::class.java)) } }) { Text("Use this") }
        }
    }
}

@Composable
private fun JobBar(p: Progress, last: Boolean) {
    val c = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.fillMaxWidth().then(if (last) Modifier.navigationBarsPadding() else Modifier)) {
            Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.title(), style = MaterialTheme.typography.titleSmall)
                    Text(p.detail(c), maxLines = if (p.running) 1 else 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { if (p.running) Files.cancel() else Files.dismiss() }) { Text(if (p.running) "Stop" else "OK") }
            }
            if (p.running) {
                if (p.totalBytes > 0) LinearProgressIndicator({ p.percent() / 100f }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun NameDialog(title: String, start: String, action: String, close: () -> Unit, done: (String) -> Unit) {
    // Ready to type a new name, with the extension left alone
    val end = start.lastIndexOf('.').takeIf { it > 0 } ?: start.length
    var text by remember { mutableStateOf(TextFieldValue(start, TextRange(0, end))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, Modifier.focusRequester(focus), singleLine = true) },
        confirmButton = { TextButton(onClick = { close(); done(text.text) }, enabled = text.text.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
