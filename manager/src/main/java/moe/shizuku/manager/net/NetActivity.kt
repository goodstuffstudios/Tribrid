@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.net

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.TribridTheme

class NetActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TribridTheme { Screen(::finish) } }
    }
}

private enum class Ask { AMOUNT, DATE, TIME, DAYS, USED, WARN, CUT, HOST, FAST }

@Composable
private fun Screen(back: () -> Unit) {
    val c = LocalContext.current
    val s by Net.status.collectAsState()
    var o by remember { mutableStateOf(Net.options) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var pickedDay by remember { mutableStateOf<Long?>(null) }
    var wholeCycle by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppUse>?>(null) }
    fun set(n: NetOptions) { Net.options = n; o = n }
    LaunchedEffect(wholeCycle, o.plan) {
        apps = null
        val now = System.currentTimeMillis()
        apps = withContext(Dispatchers.IO) { runCatching { Net.apps(if (wholeCycle) cycleAt(o.plan, now).first else midnight(now)) }.getOrDefault(emptyList()) }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Data and network", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 24.dp)) {
            item {
                Option("Watch data and network", "Shows it in the Watchdog notification, which has to stay on.", o.on) { Net.setOn(it); o = Net.options }
            }
            if (o.on) item { Now(s, o) }
            item { Heading("Your package") }
            item { Value("Data", planText(o.plan.gb)) { ask = Ask.AMOUNT } }
            item { Value("Activated", date(c, o.plan.start)) { ask = Ask.DATE } }
            item { Value("Lasts", if (o.plan.days == 1) "1 day" else "${o.plan.days} days") { ask = Ask.DAYS } }
            item { Value("Used so far", s.cycle?.let(::gbText) ?: "Turn it on first", o.on && s.cycle != null, "Correct it if your provider shows another number. The phone counts by the hour, so the first hour can be off.") { ask = Ask.USED } }
            item { Heading("Each day") }
            item { Value("Warn me at", planText(o.warnGb)) { ask = Ask.WARN } }
            item { Option("Pause mobile data", "At the amount below, until midnight. You can resume it any time, and it won't pause again that day.", o.cut) { set(o.copy(cut = it)) } }
            item { Value("Pause at", planText(o.cutGb), o.cut) { ask = Ask.CUT } }
            item { Heading("Steady connection") }
            item { Option("Keep it awake with pings", "A tiny message to ${o.pingHost} keeps the connection from dozing off, and shows its delay. About 3 MB a day.", o.ping) { set(o.copy(ping = it)) } }
            if (o.ping) {
                item {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(8.dp, 4.dp)) {
                        val every = listOf(2, 5, 10, 30)
                        every.forEachIndexed { i, n -> SegmentedButton(o.pingEvery == n, { set(o.copy(pingEvery = n)) }, SegmentedButtonDefaults.itemShape(i, every.size)) { Text("$n s") } }
                    }
                }
                item { Option("With the screen off too", "Keeps the phone from sleeping, so it uses clearly more battery.", o.pingAsleep) { set(o.copy(pingAsleep = it)) } }
                item { Value("Send to", o.pingHost) { ask = Ask.HOST } }
            }
            if (Net.canKeepFast()) item {
                Option("Stay on 5G and 4G", when (s.fast.takeIf { o.keepFast && o.on }) {
                    Fast.ON -> "On. The phone won't drop to 3G or 2G."
                    Fast.NO_SIGNAL -> "No 4G or 5G here, so everything is allowed for 15 minutes."
                    Fast.UNSUPPORTED -> "The phone didn't accept this."
                    else -> "Keeps the data SIM from dropping to 3G or 2G. Pings help 5G stay active."
                }, o.keepFast, o.on) { if (it) ask = Ask.FAST else set(o.copy(keepFast = false)) }
            }
            item { Heading("Mobile data by app") }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(8.dp, 4.dp)) {
                    listOf("Today", "This cycle").forEachIndexed { i, t -> SegmentedButton(wholeCycle == (i == 1), { wholeCycle = i == 1 }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(t) } }
                }
            }
            val list = apps
            if (list.isNullOrEmpty()) item { Text(if (list == null) "Counting…" else "Nothing over 1 MB", Modifier.padding(8.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else items(list) { a ->
                Column(Modifier.fillMaxWidth().padding(8.dp, 8.dp)) {
                    Row { Text(a.label, Modifier.weight(1f), maxLines = 1); Text(gbText(a.bytes), fontWeight = FontWeight.Medium) }
                    LinearProgressIndicator({ a.bytes.toFloat() / list[0].bytes }, Modifier.fillMaxWidth().padding(top = 6.dp), drawStopIndicator = {})
                }
            }
        }
    }
    val close = { ask = null }
    when (ask) {
        Ask.AMOUNT -> Number("Data in the package", "GB. 1 TB is 1000 GB.", o.plan.gb.toString(), close) { set(o.copy(plan = o.plan.copy(gb = it.toInt().coerceAtLeast(1)))) }
        Ask.DAYS -> Number("How many days it lasts", "days", o.plan.days.toString(), close) { set(o.copy(plan = o.plan.copy(days = it.toInt().coerceIn(1, 3650)))) }
        Ask.WARN -> Number("Warn me at", "GB a day", trim(o.warnGb), close) { set(o.copy(warnGb = it)) }
        Ask.CUT -> Number("Pause mobile data at", "GB a day", trim(o.cutGb), close) { set(o.copy(cutGb = it)) }
        Ask.USED -> Number("Used so far in this cycle", "GB", trim((s.cycle ?: 0) / 1e8.toLong() / 10.0), close, zero = true) { Net.correct((it * GB).toLong()) }
        Ask.HOST -> {
            var text by remember { mutableStateOf(o.pingHost) }
            val good = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""").matchEntire(text.trim())?.groupValues?.drop(1)?.all { it.toInt() < 256 } == true
            AlertDialog(onDismissRequest = close, title = { Text("Send pings to") },
                text = { OutlinedTextField(text, { text = it }, singleLine = true, isError = !good, supportingText = { Text("A number address, such as 1.1.1.1 (Cloudflare) or 8.8.8.8 (Google)") }) },
                confirmButton = { TextButton({ set(o.copy(pingHost = text.trim())); close() }, enabled = good) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } })
        }
        Ask.FAST -> AlertDialog(onDismissRequest = close, title = { Text("Can this SIM call over 4G?") },
            text = { Text("While this is on, calls on your data SIM need calling over 4G (VoLTE). Without it, people may not reach you.\n\nMake a test call after switching it on. Switching it off puts your own setting back.") },
            confirmButton = { TextButton({ set(o.copy(keepFast = true)); close() }) { Text("Turn on") } }, dismissButton = { TextButton(close) { Text("Cancel") } })
        Ask.DATE -> {
            // The date picker works in UTC days
            val zone = TimeZone.getDefault()
            val state = rememberDatePickerState(o.plan.start + zone.getOffset(o.plan.start))
            DatePickerDialog(onDismissRequest = close, confirmButton = { TextButton({ pickedDay = state.selectedDateMillis; ask = if (pickedDay == null) null else Ask.TIME }) { Text("Next") } },
                dismissButton = { TextButton(close) { Text("Cancel") } }) { DatePicker(state) }
        }
        Ask.TIME -> {
            val was = remember { Calendar.getInstance().apply { timeInMillis = o.plan.start } }
            val state = rememberTimePickerState(was[Calendar.HOUR_OF_DAY], was[Calendar.MINUTE], android.text.format.DateFormat.is24HourFormat(c))
            AlertDialog(onDismissRequest = close, title = { Text("At what time?") }, text = { TimeInput(state) },
                confirmButton = {
                    TextButton({
                        val day = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = pickedDay!! }
                        val at = Calendar.getInstance().apply { clear(); set(day[Calendar.YEAR], day[Calendar.MONTH], day[Calendar.DAY_OF_MONTH], state.hour, state.minute) }
                        set(o.copy(plan = o.plan.copy(start = at.timeInMillis)))
                        close()
                    }) { Text("Save") }
                }, dismissButton = { TextButton(close) { Text("Cancel") } })
        }
        null -> {}
    }
}

private fun trim(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()

@Composable
private fun Now(s: NetStatus, o: NetOptions) {
    val c = LocalContext.current
    Surface(Modifier.padding(vertical = 8.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    for ((icon, name, speed) in listOf(Triple(R.drawable.ic_net_down, "Download", s.down), Triple(R.drawable.ic_net_up, "Upload", s.up)))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(icon), name, Modifier.size(24.dp))
                            Text(speedText(speed), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        }
                }
                Text(s.kind ?: "Offline", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            if (o.ping && s.pings.last.isNotEmpty()) Text(
                listOfNotNull(s.pings.typical?.let { "Usual delay $it ms" }, s.pings.jitter?.let { "varies by $it ms" }, "${s.pings.lost} of ${s.pings.last.size} pings lost").joinToString(", "),
                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
            if (s.today != null && s.cycle != null) {
                Use("Today", "since midnight", s.today, if (o.cut) o.cutGb else o.warnGb)
                Use("Package", "since ${date(c, cycleAt(o.plan, System.currentTimeMillis()).first)}, today included", s.cycle, o.plan.gb.toDouble())
                Text("To last until it renews on ${date(c, s.cycleEnd)}, use up to ${gbText(perDay(o.plan, s.cycle - s.today, System.currentTimeMillis(), s.cycleEnd))} a day.",
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
            } else Text("Start the Tribrid service once, so it can read data use.", Modifier.padding(top = 12.dp))
            if (s.paused) Button({ Net.act(Net.RESUME) }, Modifier.padding(top = 12.dp)) { Text("Resume mobile data") }
        }
    }
}

@Composable
private fun Use(name: String, since: String, used: Long, limit: Double) {
    Row(Modifier.padding(top = 12.dp)) { Column(Modifier.weight(1f)) { Text(name); Text(since, style = MaterialTheme.typography.bodySmall) }; Text(ofText(used, limit), fontWeight = FontWeight.Medium) }
    LinearProgressIndicator({ (used / (limit * GB)).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 6.dp),
        color = if (used >= limit * GB) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(8.dp, 20.dp, 8.dp, 4.dp), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.titleSmall)

@Composable
private fun Value(title: String, value: String, enabled: Boolean = true, detail: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).padding(8.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val dim = if (enabled) 1f else 0.5f
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface.copy(dim))
            if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Text(value, color = MaterialTheme.colorScheme.primary.copy(dim), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Option(title: String, detail: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(on, null, enabled = enabled)
    }
}

@Composable
private fun Number(title: String, unit: String, old: String, close: () -> Unit, zero: Boolean = false, save: (Double) -> Unit) {
    var text by remember { mutableStateOf(old) }
    val n = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it < 100_000 && (it > 0 || zero && it == 0.0) }
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, isError = n == null, supportingText = { Text(unit) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)) },
        confirmButton = { TextButton({ save(n!!); close() }, enabled = n != null) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } })
}
