@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package moe.shizuku.manager.freeze

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.shizuku.manager.sd.AppIcon
import moe.shizuku.manager.sd.TribridTheme

/** Frozen apps over whatever is on screen: tap one to open it. Reached from the Watchdog notification. */
class FrozenPanelActivity : FreezeHost() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TribridTheme {
                Panel(this, all?.let(::ordered), ::finish) {
                    // In Tribrid's own task, or Back from the next panel would lead there
                    startActivity(Intent(this, FreezeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
            }
        }
    }

    override fun load() = Freezer.apps(keptOnly = true)
    override fun quick() = Freezer.remembered().ifEmpty { null }
    override fun opened() = finish()
}

@Composable
private fun Panel(host: FreezeHost, apps: List<FreezeApp>?, close: () -> Unit, manage: () -> Unit) {
    var sorting by remember { mutableStateOf(false) }
    val awake = apps.orEmpty().filter { !it.frozen && !it.asleep }
    ModalBottomSheet(onDismissRequest = close) {
        Row(Modifier.padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(host.busy ?: "Frozen apps", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (awake.isNotEmpty()) TextButton(onClick = { host.freeze(awake.map { it.pkg }) }, enabled = host.busy == null) { Text("Freeze ${awake.size} awake") }
            Box {
                TextButton(onClick = { sorting = true }) { Text("Sort") }
                SortMenu(host, sorting) { sorting = false }
            }
            TextButton(onClick = manage) { Text("Edit") }
        }
        if (apps == null || host.busy != null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) else Spacer(Modifier.height(4.dp))
        if (apps?.isEmpty() == true) Text("No frozen apps yet. Tap Edit to choose some.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(80.dp), Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 24.dp)) {
            items(apps.orEmpty(), key = { it.pkg }) { Tile(host, it) }
        }
    }
}

@Composable
private fun Tile(host: FreezeHost, app: FreezeApp) {
    var menu by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .combinedClickable(enabled = host.busy == null, onClickLabel = "Open", onLongClickLabel = "More", onLongClick = { menu = true }) { host.open(app) }
                .padding(4.dp, 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.alpha(if (app.frozen || app.asleep) 0.6f else 1f)) { AppIcon(app.pkg, 52.dp) }
            Text(app.label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
        FreezeMenu(host, app, menu) { menu = false }
    }
}
