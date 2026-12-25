package moe.shizuku.manager.devhide

import android.app.ActivityManager
import android.app.TaskStackListener
import android.content.ComponentName
import android.os.Build
import android.os.IBinder
import android.util.Log
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Android tells this which app is coming to the front, before that app has loaded.
 * Registering needs the service, but the system then holds on to it directly, so it keeps
 * working while the service is down.
 */
class FrontWatcher(private val onFront: (pkg: String, certain: Boolean) -> Unit) : TaskStackListener() {

    override fun onTaskCreated(taskId: Int, componentName: ComponentName?) {
        componentName?.let { onFront(it.packageName, false) }
    }

    override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
        (taskInfo.topActivity ?: taskInfo.baseActivity ?: taskInfo.baseIntent.component)?.let { onFront(it.packageName, true) }
    }

    /** Android 9 only gives the number of the task, so ask which app that is. */
    override fun onTaskMovedToFront(taskId: Int) {
        runCatching {
            val am = activityManager()
            val tasks = Class.forName("android.app.IActivityManager").getMethod("getTasks", Int::class.javaPrimitiveType).invoke(am, 3) as List<*>
            tasks.filterIsInstance<ActivityManager.RunningTaskInfo>().firstOrNull { it.id == taskId }
        }.onFailure { Log.w("DevHide", "Can't see which app opened", it) }.getOrNull()?.let(::onTaskMovedToFront)
    }

    private fun activityManager(): Any? = Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java)
        .invoke(null, ShizukuBinderWrapper(SystemServiceHelper.getSystemService("activity")))

    fun register(): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return runCatching {
            if (Build.VERSION.SDK_INT == 28) {
                Class.forName("android.app.IActivityManager")
                    .getMethod("registerTaskStackListener", Class.forName("android.app.ITaskStackListener")).invoke(activityManager(), this)
                return@runCatching
            }
            val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("activity_task"))
            val atm = Class.forName("android.app.IActivityTaskManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            Class.forName("android.app.IActivityTaskManager")
                .getMethod("registerTaskStackListener", Class.forName("android.app.ITaskStackListener")).invoke(atm, this)
        }.onFailure { Log.w("DevHide", "Can't watch for apps opening", it) }.isSuccess
    }
}
