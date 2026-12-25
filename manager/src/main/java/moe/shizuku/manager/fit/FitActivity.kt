@file:OptIn(ExperimentalMaterial3Api::class)

package moe.shizuku.manager.fit

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon as TileIcon
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.R
import moe.shizuku.manager.sd.TribridTheme

class FitActivity : ComponentActivity() {
    private var apps by mutableStateOf<List<Pair<String, String>>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TribridTheme { Screen(apps, ::finish, ::open) } }
        CoroutineScope(Dispatchers.IO).launch {
            val found = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .distinctBy { it.activityInfo.packageName }.map { it.activityInfo.packageName to it.activityInfo.applicationInfo.loadLabel(packageManager).toString() }
                .sortedWith(compareBy<Pair<String, String>> { it.first !in Fit.always }.thenBy { it.second.lowercase() })
            withContext(Dispatchers.Main) { apps = found }
        }
    }

    /** Not tied to this screen, which goes to the background right away. */
    private fun open(pkg: String) {
        val app = applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            Fit.open(pkg)?.let { withContext(Dispatchers.Main) { Toast.makeText(app, it, Toast.LENGTH_LONG).show() } }
        }
    }
}

@Composable
private fun Screen(apps: List<Pair<String, String>>?, back: () -> Unit, open: (String) -> Unit) {
    val c = LocalContext.current
    var always by remember { mutableStateOf(Fit.always) }
    var query by remember { mutableStateOf("") }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Room for the buttons", fontWeight = FontWeight.Bold) },
            navigationIcon = { IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_sd_back), "Back") } })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp)) {
            item {
                Text("For apps that slip under the back, home and recents buttons. The app ends above them until you close it.", Modifier.padding(8.dp), style = MaterialTheme.typography.bodyLarge)
                Text("Quickest: the Fit app tile in the quick settings. Pull them down over the app and tap it. Tap again for the full height.", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (Build.VERSION.SDK_INT >= 33) FilledTonalButton({
                    c.getSystemService(StatusBarManager::class.java).requestAddTileService(ComponentName(c, FitTile::class.java), "Fit app",
                        TileIcon.createWithResource(c, R.drawable.ic_fit_24), c.mainExecutor) {}
                }, Modifier.padding(8.dp)) { Text("Add the tile") }
                Text("Or tap an app below to open it that way once. Its switch does it every time, which keeps the Watchdog on. The app stays upright meanwhile: for sideways video, tap the tile to give it the full screen back.", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text("Search apps") }, singleLine = true)
                if (apps == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            items(apps.orEmpty().filter { it.second.contains(query.trim(), true) || it.first.contains(query.trim(), true) }, key = { it.first }) { (pkg, label) ->
                Row(Modifier.fillMaxWidth().clickable { open(pkg) }.padding(8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f).padding(end = 16.dp), style = MaterialTheme.typography.titleMedium)
                    Switch(pkg in always, { Fit.setAlways(pkg, it); always = Fit.always }, Modifier.semantics { contentDescription = "Always for $label" })
                }
            }
        }
    }
}
