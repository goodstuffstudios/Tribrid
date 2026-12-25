@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package moe.shizuku.manager.boost

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme

private data class GameApp(val pkg: String, val label: String, val isGame: Boolean)

class BoostActivity : ComponentActivity() {
    private var all by mutableStateOf<List<GameApp>>(emptyList())
    private var chosen by mutableStateOf(Boost.games)
    private var options by mutableStateOf(Boost.options)
    private var scales by mutableStateOf<Map<String, Int>>(emptyMap()) // only games that support it

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            all = withContext(Dispatchers.IO) {
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                packageManager.queryIntentActivities(launcher, PackageManager.MATCH_DISABLED_COMPONENTS)
                    .map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }.filter { it.packageName != packageName }
                    .map { GameApp(it.packageName, it.loadLabel(packageManager).toString(), isGame(it)) }
                    .sortedWith(compareBy({ it.pkg !in chosen }, { !it.isGame }, { it.label.lowercase() }))
            }
        }
        setContent {
            val watching by DevHide.watching.collectAsState()
            val sessions by Boost.sessions.collectAsState()
            TribridTheme {
                Screen(all, chosen, options, scales, sessions, watching, ::finish,
                    onOptions = { Boost.options = it; options = it },
                    onGame = { pkg, on -> choose(pkg, on) }, onScale = ::scale, onForget = Boost::forgetSessions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadScales()
    }

    @Suppress("DEPRECATION")
    private fun isGame(i: ApplicationInfo) =
        Build.VERSION.SDK_INT >= 26 && i.category == ApplicationInfo.CATEGORY_GAME || i.flags and ApplicationInfo.FLAG_IS_GAME != 0

    private fun loadScales() {
        lifecycleScope.launch {
            scales = withContext(Dispatchers.IO) { chosen.filter(Boost::canScale).associateWith(Boost::scaleOf) }
        }
    }

    private fun choose(pkg: String, on: Boolean) {
        Boost.setGame(pkg, on)
        chosen = Boost.games
        lifecycleScope.launch {
            // Don't leave a game blurry after it is taken off the list
            if (!on && Boost.scaleOf(pkg) < 100) withContext(Dispatchers.IO) { Boost.setScale(pkg, 100) }
            loadScales()
        }
    }

    private fun scale(pkg: String, percent: Int) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { Boost.setScale(pkg, percent) }
            if (ok) scales = scales + (pkg to percent)
            Toast.makeText(this@BoostActivity,
                if (ok) "Close the game fully and open it again to see this" else "The phone didn't accept that", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun Screen(
    all: List<GameApp>, chosen: Set<String>, o: BoostOptions, scales: Map<String, Int>, sessions: List<Session>, watching: Boolean,
    back: () -> Unit, onOptions: (BoostOptions) -> Unit, onGame: (String, Boolean) -> Unit, onScale: (String, Int) -> Unit, onForget: (String) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var query by remember { mutableStateOf("") }
    val shown = remember(all, query) { all.filter { query.isBlank() || it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) } }
    val hz = remember { Boost.maxHz() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Game boost", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 24.dp),
        ) {
            item("status") {
                val good = watching || chosen.isEmpty()
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = if (good) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer,
                    contentColor = if (good) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text(
                            when {
                                chosen.isEmpty() -> "Choose games below"
                                !good -> "Waiting for the service"
                                o.measureOnly -> "Measuring without boost"
                                else -> "On for ${chosen.size} ${if (chosen.size == 1) "game" else "games"}"
                            },
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "Open games as usual. Everything goes back 10 seconds after you leave. Tribrid measures the frame rate, so you can see whether it helps.",
                            Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            item("options") {
                Column(Modifier.padding(top = 8.dp)) {
                    if (hz > 60) Option("Hold the screen at $hz Hz", "Stops it dropping to 60. Eases off if the phone gets very hot.", o.refresh, !o.measureOnly) { onOptions(o.copy(refresh = it)) }
                    Option("Close background apps first", "Frees memory. Music and calls keep going, but other apps take longer to reopen.", o.memory, !o.measureOnly) { onOptions(o.copy(memory = it)) }
                    Option("Pause battery saver", "It slows the processor.", o.saver, !o.measureOnly) { onOptions(o.copy(saver = it)) }
                    Option("Do not disturb", "Only priority calls and messages come through.", o.quiet, !o.measureOnly) { onOptions(o.copy(quiet = it)) }
                    Option("Measure only", "Plays without boost, to have something to compare with.", o.measureOnly, true) { onOptions(o.copy(measureOnly = it)) }
                }
            }
            item("search") {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true)
            }
            items(shown, key = { it.pkg }) { app ->
                val on = app.pkg in chosen
                Column {
                    Row(
                        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { onGame(app.pkg, it) }.padding(8.dp, 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIcon(app.pkg)
                        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            Text(app.label, style = MaterialTheme.typography.titleMedium)
                            if (app.isGame) Text("Game", color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(on, null)
                    }
                    if (on) GameDetails(app.pkg, scales[app.pkg], sessions.filter { it.pkg == app.pkg }, onScale, onForget)
                }
            }
        }
    }
}

@Composable
private fun GameDetails(pkg: String, scale: Int?, sessions: List<Session>, onScale: (String, Int) -> Unit, onForget: (String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.padding(start = 68.dp, end = 8.dp, bottom = 12.dp)) {
        if (pkg in DevHide.apps && DevHide.includeUsb) Text(
            "Can't boost while USB debugging is hidden from this app, because that pauses the service.",
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
        )
        if (scale != null) {
            Text("Sharpness", style = MaterialTheme.typography.titleSmall)
            Text("Lower is smoother in heavy games, and blurrier.", color = muted, style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (p in listOf(100, 85, 70, 50)) FilterChip(p == scale, { if (p != scale) onScale(pkg, p) }, { Text(if (p == 100) "Full" else "$p%") })
            }
        }
        val results = remember(sessions) { summarize(sessions) }
        for ((setup, fps) in results) Row(Modifier.padding(top = 4.dp)) {
            Text(setup, Modifier.weight(1f), color = muted, style = MaterialTheme.typography.bodyMedium)
            Text("$fps fps", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
        }
        if (results.isEmpty()) Text("Play for a minute or more to get a result.", Modifier.padding(top = 4.dp), color = muted, style = MaterialTheme.typography.bodySmall)
        else {
            Text(
                "Average over ${sessions.size} ${if (sessions.size == 1) "session" else "sessions"}" +
                    (if (sessions.any { it.hot }) ". The phone got very hot at least once." else ". Compare similar parts of the game."),
                Modifier.padding(top = 4.dp), color = muted, style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = { onForget(pkg) }, contentPadding = PaddingValues(0.dp)) { Text("Clear results") }
        }
    }
}

@Composable
private fun Option(title: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(8.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(on, null, enabled = enabled)
    }
}
