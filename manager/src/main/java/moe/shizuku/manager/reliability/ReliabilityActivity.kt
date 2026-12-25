@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.reliability

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.sd.TribridTheme
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsHelper
import moe.shizuku.manager.utils.ShizukuStateMachine

class ReliabilityActivity : ComponentActivity() {
    private var checks by mutableStateOf<List<Check>>(emptyList())
    private var busy by mutableStateOf(false)
    private val listener: (ShizukuStateMachine.State) -> Unit = { reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ShizukuStateMachine.addListener(listener)
        setContent { TribridTheme { Screen(checks, busy, ::finish, ::fixAll) } }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(listener)
        super.onDestroy()
    }

    private fun reload() {
        lifecycleScope.launch { checks = withContext(Dispatchers.IO) { Reliability.checks(this@ReliabilityActivity) } }
    }

    private fun fixAll() {
        busy = true
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { Reliability.fixAll(applicationContext) } }
            // The service does this silently; without it, ask through the system dialog
            if (!SettingsHelper.isIgnoringBatteryOptimizations(this@ReliabilityActivity))
                runCatching { SettingsHelper.requestIgnoreBatteryOptimizations(this@ReliabilityActivity) }
            checks = withContext(Dispatchers.IO) { Reliability.checks(this@ReliabilityActivity) }
            busy = false
        }
    }
}

/** Whether a USB cable connects the phone to something. */
@Composable
private fun usbConnected(): Boolean {
    val context = LocalContext.current
    var connected by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { connected = i.getBooleanExtra("connected", false) }
        }
        // Sticky system broadcast: arrives at once with the current state
        ContextCompat.registerReceiver(context, receiver, IntentFilter("android.hardware.usb.action.USB_STATE"), ContextCompat.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    return connected
}

@Composable
private fun ComputerCard() {
    val connected = usbConnected()
    var confirm by remember { mutableStateOf(false) }
    val allowed = DevHide.canWrite()
    Surface(Modifier.padding(top = 12.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Connect to a computer", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    !allowed -> "Start the service once first."
                    connected -> "Cable connected. If the computer isn't allowed yet, this brings up the Allow USB debugging prompt."
                    else -> "Connect a USB cable first. A charger or a charge-only cable won't work."
                },
                Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            FilledTonalButton(onClick = { confirm = true }, enabled = connected && allowed, modifier = Modifier.padding(top = 12.dp)) {
                Text("Show the prompt")
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Restart USB debugging?") },
        text = {
            Text(
                "The service stops for a few seconds. " +
                    (if (EnvironmentUtils.isWifiRequired()) "It needs Wi-Fi to come back. " else "") +
                    "The prompt appears only if adb is running on the computer and it isn't allowed yet.",
            )
        },
        confirmButton = { TextButton(onClick = { confirm = false; DevHide.askThisComputer() }) { Text("Restart") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Screen(checks: List<Check>, busy: Boolean, back: () -> Unit, fix: () -> Unit) {
    val context = LocalContext.current
    val open = checks.count { it.ok == false }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reliability", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 24.dp),
        ) {
            if (checks.isNotEmpty()) item {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = if (open == 0) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer,
                    contentColor = if (open == 0) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text(
                            if (open == 0) "Everything is set" else "$open ${if (open == 1) "thing" else "things"} to fix",
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        )
                        if (open > 0) Button(onClick = fix, enabled = !busy, modifier = Modifier.padding(top = 12.dp)) {
                            Text(if (busy) "Fixing…" else "Fix what's possible")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            items(checks, key = { it.title }) { c ->
                Row(Modifier.fillMaxWidth().padding(8.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(when (c.ok) { true -> R.drawable.ic_sd_check; false -> R.drawable.ic_sd_close; null -> R.drawable.ic_outline_info_24 }),
                        when (c.ok) { true -> "OK"; false -> "Needs attention"; null -> "Can't be checked" },
                        tint = when (c.ok) {
                            true -> MaterialTheme.colorScheme.secondary
                            false -> MaterialTheme.colorScheme.error
                            null -> MaterialTheme.colorScheme.primary
                        },
                    )
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(c.title, style = MaterialTheme.typography.titleMedium)
                        Text(c.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (c.ok != true && c.open != null) TextButton(onClick = { c.open.invoke(context) }) { Text("Open") }
                }
            }
            item("computer") { ComputerCard() }
        }
    }
}
