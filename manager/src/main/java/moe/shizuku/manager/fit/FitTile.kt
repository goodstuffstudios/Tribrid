package moe.shizuku.manager.fit

import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.sd.Platform

/** Makes room for the buttons in the app on screen, or gives it the full height back. */
class FitTile : TileService() {
    private val scope: CoroutineScope = MainScope()
    private var job: Job? = null
    private companion object { var lastClick = -1000L }

    override fun onStartListening() { refresh() }

    private fun refresh() {
        job?.cancel()
        job = scope.launch {
            val on = withContext(Dispatchers.IO) { Fit.state() }
            qsTile?.run { state = if (on == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; updateTile() }
        }
    }

    override fun onClick() {
        // Android can deliver one tap twice when it has just connected to the tile
        val now = SystemClock.elapsedRealtime()
        if (now - lastClick < 1000) return
        lastClick = now
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                Fit.toggle().also { if (it == null) runCatching { Platform.shell("cmd", "statusbar", "collapse") } }
            }
            if (problem != null) Toast.makeText(applicationContext, problem, Toast.LENGTH_LONG).show()
            refresh()
        }
    }
}
