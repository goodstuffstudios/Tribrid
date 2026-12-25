package moe.shizuku.manager.service

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.utils.ShizukuStateMachine.State
import moe.shizuku.manager.worker.AdbStartWorker

object KeepAlive {

    // A live server hands its binder to a new app process shortly after the process starts
    private const val BINDER_GRACE_MS = 10_000L

    /** Starts the service again if it should be running but isn't. Returns true if it was already fine. */
    suspend fun ensureRunning(context: Context): Boolean {
        if (!ShizukuSettings.isServiceWanted() || DevHide.usbHidden) return true
        val alive = withTimeoutOrNull(BINDER_GRACE_MS) {
            ShizukuStateMachine.asFlow().first { it == State.RUNNING || it == State.STARTING }
        } != null
        if (alive || !ShizukuSettings.isServiceWanted()) return true
        // Don't restart a start that is under way, or one that waits for Wi-Fi and really needs it.
        // The local debugging port may have opened since it was queued, and then it needn't wait.
        if (AdbStartWorker.isRunning(context)) return false
        if (AdbStartWorker.isPending(context) && EnvironmentUtils.isWifiRequired()) return false
        ShizukuReceiverStarter.start(context)
        return false
    }
}
