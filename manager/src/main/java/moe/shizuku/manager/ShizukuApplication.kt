package moe.shizuku.manager

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.topjohnwu.superuser.Shell
import moe.shizuku.manager.ktx.logd
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ShizukuStateMachine
import moe.shizuku.manager.boost.Boost
import moe.shizuku.manager.devhide.DevHide
import moe.shizuku.manager.backup.Backups
import moe.shizuku.manager.files.AutoMove
import moe.shizuku.manager.remove.Remover
import moe.shizuku.manager.files.Files
import moe.shizuku.manager.freeze.Freezer
import moe.shizuku.manager.patch.Patch
import moe.shizuku.manager.running.Running
import moe.shizuku.manager.worker.CacheWorker
import moe.shizuku.manager.worker.HealthCheckWorker
import moe.shizuku.manager.worker.MoveWorker
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.core.util.BuildUtils.atLeast30
import rikka.material.app.LocaleDelegate
import rikka.shizuku.Shizuku

class ShizukuApplication : Application() {

    companion object {

        init {
            logd("ShizukuApplication", "init")

            Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_REDIRECT_STDERR))
            if (Build.VERSION.SDK_INT >= 28) {
                HiddenApiBypass.setHiddenApiExemptions("")
            }
            if (atLeast30) {
                System.loadLibrary("adb")
            }
        }

        lateinit var application: ShizukuApplication
            private set

        lateinit var appContext: Context
            private set

    }

    private fun init(context: Context) {
        ShizukuSettings.initialize(context)
        LocaleDelegate.defaultLocale = ShizukuSettings.getLocale()
        AppCompatDelegate.setDefaultNightMode(ShizukuSettings.getNightMode())

        Files.init(context.applicationContext ?: context)
        Boost.init(context.applicationContext ?: context)
        Freezer.init(context.applicationContext ?: context)
        moe.shizuku.manager.fit.Fit.init(context.applicationContext ?: context)
        moe.shizuku.manager.traces.Traces.init(context.applicationContext ?: context)
        moe.shizuku.manager.ftp.Ftp.init(context.applicationContext ?: context)
        moe.shizuku.manager.net.Net.init(context.applicationContext ?: context)
        Running.init(context.applicationContext ?: context)
        Remover.init(context.applicationContext ?: context)
        Backups.init(context.applicationContext ?: context)
        Patch.init(context.applicationContext ?: context)
        DevHide.init(context.applicationContext ?: context)
        ShizukuStateMachine.addListener { if (it == ShizukuStateMachine.State.RUNNING) WatchdogService.tellService() }
        val unlocked = context.getSystemService(UserManager::class.java).isUserUnlocked
        if (ShizukuSettings.getWatchdog()) {
            WatchdogService.start(context)
            if (unlocked) HealthCheckWorker.sync(context)
        }
        if (unlocked) CacheWorker.sync(context)
        AutoMove.load()
        if (unlocked) MoveWorker.sync(context)
    }

    override fun onCreate() {
        super.onCreate()
        application = this
        appContext = applicationContext
        init(this)
    }

}
