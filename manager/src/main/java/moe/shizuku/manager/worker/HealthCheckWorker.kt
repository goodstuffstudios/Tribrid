package moe.shizuku.manager.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.KeepAlive
import moe.shizuku.manager.service.WatchdogService

/**
 * Second line of defence. Some vendors (Samsung, Xiaomi) kill the watchdog service together with the
 * app; the system still runs this, which brings both the watchdog and the service back.
 */
class HealthCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!ShizukuSettings.getWatchdog()) return Result.success()
        if (!WatchdogService.isRunning()) WatchdogService.start(applicationContext)
        KeepAlive.ensureRunning(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "health_check"

        @JvmStatic
        fun sync(context: Context) {
            val wm = WorkManager.getInstance(context)
            if (ShizukuSettings.getWatchdog()) {
                wm.enqueueUniquePeriodicWork(
                    NAME, ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<HealthCheckWorker>(15, TimeUnit.MINUTES).build()
                )
            } else {
                wm.cancelUniqueWork(NAME)
            }
        }
    }
}
