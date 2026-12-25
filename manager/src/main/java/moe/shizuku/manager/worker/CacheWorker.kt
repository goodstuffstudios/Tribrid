package moe.shizuku.manager.worker

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.cache.CacheCleaner
import moe.shizuku.manager.cache.dueReason
import moe.shizuku.manager.sd.SdViewModel
import moe.shizuku.manager.service.KeepAlive
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Looks every 15 minutes whether caches should be cleared. The system keeps this across reboots. */
class CacheWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        CacheCleaner.loadHistory()
        val last = CacheCleaner.history.value.firstOrNull()
        val screenOn = applicationContext.getSystemService(PowerManager::class.java).isInteractive
        val reason = dueReason(
            CacheCleaner.plan, System.currentTimeMillis(), last?.time ?: 0, last?.freed ?: 0, CacheCleaner.freeBytes(), screenOn,
        ) ?: return@withContext Result.success()
        // Don't pull space from under a move; the next check is soon
        if (SdViewModel.liveBatch.value?.finished == false) return@withContext Result.success()

        // Brings the service back if it should be running; does nothing if the user stopped it
        KeepAlive.ensureRunning(applicationContext)
        withTimeoutOrNull(60_000) { ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING } }
            ?: return@withContext Result.success()
        try {
            CacheCleaner.clear(applicationContext, reason)
        } catch (e: Exception) {
            Log.w("CacheWorker", "Clearing failed, trying again at the next check", e)
        }
        Result.success()
    }

    companion object {
        private const val NAME = "cache_clean"

        fun sync(context: Context) {
            val wm = WorkManager.getInstance(context)
            if (CacheCleaner.plan.active) wm.enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<CacheWorker>(15, TimeUnit.MINUTES).build(),
            ) else wm.cancelUniqueWork(NAME)
        }
    }
}
