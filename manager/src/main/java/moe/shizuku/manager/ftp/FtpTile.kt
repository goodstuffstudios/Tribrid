package moe.shizuku.manager.ftp

import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

class FtpTile : TileService() {
    private val scope = MainScope()
    private var job: Job? = null
    private companion object { var lastClick = -1000L }

    override fun onStartListening() {
        job?.cancel()
        job = scope.launch { Ftp.status.collect { s -> qsTile?.run { state = if (s.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; updateTile() } } }
    }

    override fun onStopListening() { job?.cancel() }

    override fun onClick() {
        // Android can deliver one tap twice when it has just connected to the tile
        val now = SystemClock.elapsedRealtime()
        if (now - lastClick < 1000) return
        lastClick = now
        val flip = { Ftp.options.let { Ftp.set(it.copy(on = !it.on)) } }
        if (isLocked) unlockAndRun { flip() } else flip()
    }
}
