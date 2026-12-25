package moe.shizuku.manager.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.files.AutoMove
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.sd.SdViewModel
import moe.shizuku.manager.service.KeepAlive
import moe.shizuku.manager.utils.ShizukuStateMachine

/** Looks every 15 minutes for files that an automatic move should take. */
class MoveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Leave the card to a job the user started; the next check is soon
        if (Files.job.value?.running == true || SdViewModel.liveBatch.value?.finished == false) return Result.success()
        KeepAlive.ensureRunning(applicationContext)
        withTimeoutOrNull(60_000) { ShizukuStateMachine.asFlow().first { it == ShizukuStateMachine.State.RUNNING } }
            ?: return Result.success()
        AutoMove.run()
        return Result.success()
    }

    companion object {
        private const val NAME = "auto_move"

        fun sync(context: Context) {
            val wm = WorkManager.getInstance(context)
            if (AutoMove.rules.value.any { it.on }) wm.enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<MoveWorker>(15, TimeUnit.MINUTES).build(),
            ) else wm.cancelUniqueWork(NAME)
        }
    }
}
