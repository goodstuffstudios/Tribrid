@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.sd

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import moe.shizuku.manager.R
import kotlinx.coroutines.withContext

private val Verdict.tab
    get() = when (this) {
        Verdict.READY -> "Can move"
        Verdict.NEEDS_FORCE -> "Needs Force allow"
        Verdict.ON_SD -> "On SD card"
        Verdict.LOCKED -> "Can't move"
    }

private val LockReason.text
    get() = when (this) {
        LockReason.SYSTEM -> "system app"
        LockReason.DEVICE_ADMIN -> "active device admin"
        LockReason.SELF -> "Tribrid can't move itself"
        LockReason.PHONE_REFUSES -> "this phone won't put it on the card"
    }

@Composable
fun SdScreen(
    vm: SdViewModel,
    back: () -> Unit,
    openAppInfo: (String) -> Unit,
    openDeveloperOptions: () -> Unit,
    openStorageSettings: () -> Unit,
    shareDiagnostics: () -> Unit,
    beforeMove: () -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val snap = s.snapshot
    val apps = snap?.apps.orEmpty()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableStateOf(Verdict.READY) }
    var query by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(s.message) {
        s.message?.let { snackbar.showSnackbar(it); vm.messageShown() }
    }
    // The tab disappears once Force allow is on.
    LaunchedEffect(snap?.forceAllow) { if (snap?.forceAllow == true && tab == Verdict.NEEDS_FORCE) tab = Verdict.READY }

    val counts = remember(apps) { apps.groupingBy { it.verdict }.eachCount() }
    val shown = remember(apps, tab, query) {
        apps.filter {
            it.verdict == tab &&
                (query.isBlank() || it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true))
        }
    }
    val selectable = s.canMove && (tab == Verdict.READY || tab == Verdict.ON_SD)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Apps on SD card", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") }
                },
                actions = {
                    IconButton(onClick = vm::refresh) {
                        Icon(painterResource(R.drawable.ic_sd_refresh), "Refresh")
                    }
                },
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = selectable && s.selected.isNotEmpty(),
                enter = slideInVertically { it }, exit = slideOutVertically { it },
            ) { MoveBar(s, toCard = tab == Verdict.READY, onMove = { beforeMove(); vm.move(tab == Verdict.READY) }) }
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp,
            ),
        ) {
            item("storage") { StorageCard(snap) }
            if (snap != null) item("status") {
                StatusCard(s, openStorageSettings, shareDiagnostics)
            }
            item("force") {
                ForceRow(s) { if (s.canSwitchForce) vm.setForceAllow(it) else openDeveloperOptions() }
            }
            item("tabs") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 16.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Verdict.entries.filter { it != Verdict.NEEDS_FORCE || (counts[it] ?: 0) > 0 }.forEach { v ->
                        FilterChip(
                            selected = tab == v,
                            onClick = { tab = v; vm.select(emptyList()) },
                            label = { Text("${v.tab} ${counts[v] ?: 0}") },
                        )
                    }
                }
            }
            item("search") {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text("Search apps") },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_sd_search), null) },
                    trailingIcon = if (query.isEmpty()) null else ({
                        IconButton(onClick = { query = "" }) { Icon(painterResource(R.drawable.ic_sd_close), "Clear search") }
                    }),
                )
            }
            if (selectable && shown.isNotEmpty()) item("all") {
                val all = shown.all { it.pkg in s.selected }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Largest first", Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { vm.select(if (all) emptyList() else shown.map { it.pkg }) }) {
                        Text(if (all) "Clear selection" else "Select all")
                    }
                }
            }
            if (snap == null) item("loading") {
                Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator() }
            } else if (shown.isEmpty()) item("empty") { EmptyList(tab, query, counts[Verdict.NEEDS_FORCE] ?: 0) }

            items(shown, key = { it.pkg }) { app ->
                AppRow(
                    app,
                    selected = app.pkg in s.selected,
                    onToggle = if (selectable) ({ vm.toggle(app.pkg) }) else null,
                    onOpen = { openAppInfo(app.pkg) },
                )
            }
        }
    }

    s.batch?.let { BatchSheet(it, vm::dismissBatch) }
}

@Composable
private fun StorageCard(snap: Snapshot?) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            StorageBar("Phone", snap?.phone, MaterialTheme.colorScheme.secondary, "")
            val cards = snap?.cards.orEmpty()
            if (cards.isEmpty()) StorageBar("SD card", null, MaterialTheme.colorScheme.primary, if (snap == null) "" else "Not found")
            for (card in cards) Column {
                StorageBar(card.name, card.space, MaterialTheme.colorScheme.primary, "Size unavailable")
                if (cards.size > 1) Text(
                    if (card.holdsApps) "Android keeps moved apps here" else "For files only. Android doesn't put apps here",
                    Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun StorageBar(name: String, space: Space?, color: Color, missing: String) {
    val context = LocalContext.current
    val fill by animateFloatAsState(space?.usedFraction ?: 0f, tween(700), label = name)
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (space != null) {
                Text(
                    Formatter.formatShortFileSize(context, space.free),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = color,
                )
                Text(
                    " free of ${Formatter.formatShortFileSize(context, space.total)}",
                    Modifier.padding(bottom = 3.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else Text(missing, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) { Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(color)) }
    }
}

/** One card that says how moving works right now, and what to do if it doesn't. */
@Composable
private fun StatusCard(s: UiState, openStorage: () -> Unit, shareDiagnostics: () -> Unit) {
    val snap = s.snapshot ?: return
    val good = s.canMove && snap.appsOnOther == null
    val title: String
    val body: String
    when {
        snap.appsOnOther != null -> {
            title = "Your moved apps are on ${snap.appsOnOther.name}"
            body = "Android is using the other partition for apps right now, so they seem to be missing. They aren't deleted. Restart the phone to try again, and don't clean up either partition."
        }
        snap.cardKind == CardKind.NONE -> {
            title = "Insert an SD card to move apps"
            body = "You can still see below which apps are able to move."
        }
        good -> {
            title = if (s.root) "Ready, using root" else "Ready, using the Tribrid service"
            body = if (snap.cardKind == CardKind.PORTABLE) "This phone accepts apps on your portable card. Select apps below to move them."
            else "Your card is set up as internal storage. Select apps below to move them."
        }
        !s.running -> {
            title = "Service not running"
            body = "Tap an app to open its Settings page, then choose Storage and Change. Start the service from the home screen to move apps from here."
        }
        !snap.forceAllow -> {
            title = "No app can go on this card yet"
            body = "Turn on Force allow below, then check again."
        }
        snap.cardKind == CardKind.PORTABLE -> {
            title = "This phone won't put apps on a portable card"
            body = "Moving needs a card formatted as internal storage. Formatting erases the card, so back it up first."
        }
        else -> {
            title = "No movable apps found"
            body = "The phone didn't offer this card for any installed app."
        }
    }
    Surface(
        Modifier.padding(top = 12.dp), shape = RoundedCornerShape(16.dp),
        color = if (good) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer,
        contentColor = if (good) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (good) 16.dp else 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium)
            if (!good) Row(Modifier.align(Alignment.End)) {
                val colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
                TextButton(onClick = shareDiagnostics, colors = colors) { Text("Copy details") }
                TextButton(onClick = openStorage, colors = colors) { Text("Storage settings") }
            }
        }
    }
}

@Composable
private fun ForceRow(s: UiState, onChange: (Boolean) -> Unit) {
    Surface(
        Modifier.padding(top = 12.dp), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .toggleable(value = s.snapshot?.forceAllow == true, role = Role.Switch, onValueChange = onChange)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Force allow apps on external", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (s.canSwitchForce) "Unlocks apps whose developers didn't opt in to SD cards."
                    else "Opens Developer options, where you can switch it yourself.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = s.snapshot?.forceAllow == true, onCheckedChange = null)
        }
    }
}

@Composable
private fun EmptyList(tab: Verdict, query: String, needsForce: Int) {
    Text(
        when {
            query.isNotBlank() -> "No apps here match \"${query.trim()}\"."
            tab == Verdict.READY && needsForce > 0 -> "Nothing is movable yet. Turn on Force allow to unlock $needsForce ${if (needsForce == 1) "app" else "apps"}."
            tab == Verdict.READY -> "No movable apps left on the phone."
            tab == Verdict.ON_SD -> "Apps you move to the card show up here."
            else -> "Nothing here."
        },
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private val iconCache = LruCache<String, Bitmap>(200)

@Composable
internal fun AppIcon(pkg: String, size: Dp = 44.dp) {
    val pm = LocalContext.current.packageManager
    val icon by produceState(iconCache[pkg], pkg) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { pm.getApplicationIcon(pkg) }
                // Removed apps that came with the phone still have one
                .recoverCatching { pm.getApplicationIcon(pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)) }
                .mapCatching { it.toBitmap(120, 120) }.getOrNull()
        }?.also { iconCache.put(pkg, it) }
    }
    Box(Modifier.size(size)) {
        icon?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
            ?: Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape))
    }
}

@Composable
private fun AppRow(app: AppEntry, selected: Boolean, onToggle: (() -> Unit)?, onOpen: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .then(
                if (onToggle != null) Modifier.toggleable(selected, role = Role.Checkbox) { onToggle() }
                else Modifier.clickable(onClickLabel = "Open app settings", onClick = onOpen),
            )
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.pkg)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(
                "${Formatter.formatShortFileSize(context, app.apkBytes)} app file" + (app.lock?.let { ", ${it.text}" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (app.verdict != Verdict.LOCKED && app.cautions.isNotEmpty()) Text(
                "Stops if the card is removed: " + app.cautions.joinToString { it.text },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
            )
        }
        if (onToggle != null) Checkbox(selected, onCheckedChange = null)
    }
}

@Composable
private fun MoveBar(s: UiState, toCard: Boolean, onMove: () -> Unit) {
    val picked = s.snapshot?.apps.orEmpty().filter { it.pkg in s.selected }
    val size = Formatter.formatShortFileSize(LocalContext.current, picked.sumOf { it.apkBytes })
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("${picked.size} selected", style = MaterialTheme.typography.titleMedium)
                Text(
                    "$size of app files. Running apps will close", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = onMove,
                colors = if (toCard) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(
                    MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.onSecondary,
                ),
            ) { Text(if (toCard) "Move to SD card" else "Move to phone") }
        }
    }
}

@Composable
private fun BatchSheet(batch: Batch, dismiss: () -> Unit) {
    // Stays up until every move has finished.
    val finished by rememberUpdatedState(batch.finished)
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || finished },
    )
    val done = batch.done
    val failed = batch.failed
    val where = if (batch.toCard) "SD card" else "phone"
    val color = if (batch.toCard) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(
                when {
                    !batch.finished -> "Moving to $where"
                    failed == 0 -> "Moved $done to $where"
                    else -> "Moved $done, $failed failed"
                },
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            )
            Text(
                if (batch.finished) "Checked against where each app is now installed."
                else "Keep the card in. Large apps can take a few minutes, and you can use other apps meanwhile.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val progress by animateFloatAsState(batch.progress, label = "batch")
            LinearProgressIndicator({ progress }, Modifier.fillMaxWidth().padding(vertical = 16.dp), color = color)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(batch.items, key = { it.pkg }) { item ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(item.pkg)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when (item.step) {
                                    Step.WAITING -> "Waiting"
                                    Step.MOVING -> if (item.percent > 0) "Moving, ${item.percent}%" else "Moving…"
                                    Step.DONE -> "Moved"
                                    Step.FAILED -> item.error ?: "Failed"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (item.step == Step.FAILED) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        when (item.step) {
                            Step.MOVING -> CircularProgressIndicator(Modifier.size(22.dp), color = color, strokeWidth = 3.dp)
                            Step.DONE -> Icon(painterResource(R.drawable.ic_sd_check), null, tint = color)
                            Step.FAILED -> Icon(painterResource(R.drawable.ic_sd_close), null, tint = MaterialTheme.colorScheme.error)
                            Step.WAITING -> Unit
                        }
                    }
                }
            }
            if (batch.finished) Button(onClick = dismiss, Modifier.fillMaxWidth().padding(top = 16.dp)) { Text("Done") }
        }
    }
}
