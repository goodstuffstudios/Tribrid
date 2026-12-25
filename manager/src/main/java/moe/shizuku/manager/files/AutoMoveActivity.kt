@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package moe.shizuku.manager.files

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.Card
import moe.shizuku.manager.sd.Device
import moe.shizuku.manager.sd.TribridTheme

class AutoMoveActivity : ComponentActivity() {
    private var cards by mutableStateOf<List<Card>>(emptyList())
    private var suggested by mutableStateOf<MoveRule?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val rules by AutoMove.rules.collectAsState()
            val busy by AutoMove.busy.collectAsState()
            TribridTheme { Screen(rules, suggested.takeIf { s -> rules.none { it.from == s?.from } }, cards, busy, ::finish, ::add, ::runNow) }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            cards = Device(application).cards()
            suggested = AutoMove.suggestion(cards)
        }
    }

    private fun add(r: MoveRule) {
        AutoMove.add(this, r.from, r.to, r.kind)?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
    }

    // Not tied to this screen, so leaving it doesn't stop the move
    private fun runNow(id: String) = Files.launch { AutoMove.run(id) }
}

@Composable
private fun Screen(
    rules: List<MoveRule>, suggested: MoveRule?, cards: List<Card>, busy: Boolean, back: () -> Unit, add: (MoveRule) -> Unit, runNow: (String) -> Unit,
) {
    val c = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    fun place(path: String): String {
        val root = volumeOf(path) ?: return path
        return (cards.firstOrNull { it.path == root }?.name ?: if (root.startsWith("/storage/emulated")) "Phone" else "Missing card") +
            path.removePrefix(root).replace("/", " / ")
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Automatic moves", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("about") {
                Text("Checks about every 15 minutes and moves files that haven't changed for 10 minutes. An original is only removed once its copy is complete. " +
                    "Folders inside stay where they are.", Modifier.padding(8.dp), color = muted)
            }
            suggested?.let { s ->
                item("suggested") {
                    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(20.dp)) {
                            Text("Move Reddit's saved videos", style = MaterialTheme.typography.titleMedium)
                            Text("To ${place(s.to)}. Your gallery can show them there, and they stay if you uninstall Reddit.", Modifier.padding(top = 4.dp))
                            Button(onClick = { add(s) }, Modifier.padding(top = 12.dp)) { Text("Add") }
                        }
                    }
                }
            }
            items(rules, key = { it.id }) { r ->
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(20.dp, 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(place(r.from), style = MaterialTheme.typography.bodyMedium)
                                Text("to ${place(r.to)}", style = MaterialTheme.typography.titleSmall)
                            }
                            Switch(r.on, { on -> AutoMove.update(c, r.id) { it.copy(on = on) } })
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (k in Kind.entries) FilterChip(k == r.kind, { AutoMove.update(c, r.id) { it.copy(kind = k) } }, { Text(k.label) })
                        }
                        Text(
                            if (r.lastRun == 0L) "Hasn't run yet"
                            else "Moved ${r.moved} ${if (r.moved == 1) "file" else "files"}, ${Formatter.formatShortFileSize(c, r.bytes)}. Checked ${
                                DateUtils.getRelativeTimeSpanString(r.lastRun, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}",
                            color = muted, style = MaterialTheme.typography.bodySmall,
                        )
                        if (r.problem != null) Text(r.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(onClick = { runNow(r.id) }, enabled = !busy, contentPadding = PaddingValues(0.dp, 8.dp)) { Text(if (busy) "Moving…" else "Move now") }
                            Spacer(Modifier.width(16.dp))
                            TextButton(onClick = { AutoMove.remove(c, r.id) }) { Text("Delete rule") }
                        }
                    }
                }
            }
            item("how") {
                Text("To add another, open a folder in Files, tap the three dots and choose Move from here automatically. " +
                    "Don't use it for files an app still needs, like game data or chat media.", Modifier.padding(8.dp), color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
