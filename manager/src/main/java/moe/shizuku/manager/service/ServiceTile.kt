package moe.shizuku.manager.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.ShizukuStateMachine

class ServiceTile : TileService() {
    private val listener: (ShizukuStateMachine.State) -> Unit = { show(it) }

    override fun onStartListening() = ShizukuStateMachine.addListener(listener)
    override fun onStopListening() = ShizukuStateMachine.removeListener(listener)

    private fun show(state: ShizukuStateMachine.State) {
        val tile = qsTile ?: return
        tile.state = if (state == ShizukuStateMachine.State.RUNNING) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        if (ShizukuStateMachine.isRunning()) {
            // Other apps hold access through this service, so don't let it be stopped from the lock screen
            if (isLocked) unlockAndRun { ShizukuStateMachine.stopByUser() } else ShizukuStateMachine.stopByUser()
        } else {
            CoroutineScope(Dispatchers.IO).launch { ShizukuReceiverStarter.start(applicationContext) }
        }
    }
}
