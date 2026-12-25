@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.devhide

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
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
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme

private data class HideApp(val pkg: String, val label: String)

class DevHideActivity : ComponentActivity() {
    private var all by mutableStateOf<List<HideApp>>(emptyList())
    private var chosen by mutableStateOf(DevHide.apps)
    private var usb by mutableStateOf(DevHide.includeUsb)
    private var needsWifi by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        needsWifi = EnvironmentUtils.isWifiRequired() && ShizukuSettings.getLastLaunchMode() != ShizukuSettings.LaunchMethod.ROOT
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            all = withContext(Dispatchers.IO) {
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                packageManager.queryIntentActivities(launcher, PackageManager.MATCH_DISABLED_COMPONENTS)
                    .map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }.filter { it.packageName != packageName }
                    .map { HideApp(it.packageName, it.loadLabel(packageManager).toString()) }
                    // Chosen ones on top when the screen opens; they don't jump while tapping
                    .sortedWith(compareBy({ it.pkg !in chosen }, { it.label.lowercase() }))
            }
        }
        setContent {
            val watching by DevHide.watching.collectAsState()
            TribridTheme {
                Screen(all, chosen, usb, needsWifi, watching, DevHide.canWrite(), ::finish,
                    onUsb = { DevHide.includeUsb = it; usb = it },
                    onApp = { pkg, on -> DevHide.setApp(pkg, on); chosen = DevHide.apps },
                    onOpen = DevHide::open)
            }
        }
    }
}

@Composable
private fun Screen(
    all: List<HideApp>, chosen: Set<String>, usb: Boolean, needsWifi: Boolean, watching: Boolean, allowed: Boolean, back: () -> Unit,
    onUsb: (Boolean) -> Unit, onApp: (String, Boolean) -> Unit, onOpen: (String) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var query by remember { mutableStateOf("") }
    val shown = remember(all, query) { all.filter { query.isBlank() || it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hide developer mode", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 24.dp),
        ) {
            item("status") {
                val good = allowed && (watching || chosen.isEmpty())
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = if (good) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer,
                    contentColor = if (good) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text(
                            when {
                                !allowed -> "Start the service once first"
                                chosen.isEmpty() -> "Choose apps below"
                                watching -> "On for ${chosen.size} ${if (chosen.size == 1) "app" else "apps"}"
                                else -> "Use the Open buttons for now"
                            },
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        )
                        Text(
                            when {
                                !allowed -> "That gives Tribrid the permission it needs."
                                chosen.isEmpty() || watching -> "Open the apps as usual. Developer mode switches off as they start, and comes back 30 seconds after you leave."
                                else -> "Tribrid notices apps opening by itself once the service has started."
                            },
                            Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            item("usb") {
                Row(
                    Modifier.padding(top = 12.dp).fillMaxWidth().toggleable(usb, role = Role.Switch, onValueChange = onUsb).padding(8.dp, 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Also hide USB debugging", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (usb) "Pauses the Tribrid service, and apps that use it, while a chosen app is open. It restarts afterwards."
                            else "Only developer options are hidden. The service keeps running, but some apps will still notice.",
                            color = muted, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Switch(usb, null)
                }
                if (usb && needsWifi) Text(
                    "Right now the service can only come back when Wi-Fi is on. To avoid that, start it once with Wireless debugging. It lasts until the next reboot.",
                    Modifier.padding(8.dp, 0.dp, 8.dp, 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
                )
            }
            item("search") {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true)
            }
            items(shown, key = { it.pkg }) { app ->
                val on = app.pkg in chosen
                Row(
                    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { onApp(app.pkg, it) }.padding(8.dp, 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(app.pkg)
                    Text(app.label, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
                    if (on && allowed) TextButton(onClick = { onOpen(app.pkg) }) { Text("Open") }
                    Switch(on, null)
                }
            }
        }
    }
}
