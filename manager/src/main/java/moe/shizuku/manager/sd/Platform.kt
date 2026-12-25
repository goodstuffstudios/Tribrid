package moe.shizuku.manager.sd

import android.annotation.SuppressLint
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlinx.coroutines.delay
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** android.os.storage.VolumeInfo, which isn't in the public SDK. */
class Volume(val raw: Any) {
    private fun get(name: String): Any? = raw.javaClass.getMethod(name).invoke(raw)
    val id = get("getId") as String
    val type = get("getType") as Int
    val uuid = get("getFsUuid") as String?
    val path = (get("getPath") as File?)?.path
    val writable = get("isMountedWritable") as Boolean
    val primaryPhysical = get("isPrimaryPhysical") as Boolean
    val isPhone get() = id == "private"
    val isAdopted get() = type == TYPE_PRIVATE && !isPhone
    val isPortable get() = type == TYPE_PUBLIC

    private companion object {
        const val TYPE_PUBLIC = 0
        const val TYPE_PRIVATE = 1
    }
}

/**
 * Drives the phone's own PackageManager code with the Shizuku service's identity.
 *
 * This is the same code path the Settings app uses for Storage > Change, including any changes the
 * phone maker made to it, so portable cards work wherever the maker supports them.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
class Platform(private val app: Application) {

    fun volumes(): List<Volume> {
        val sm = app.getSystemService(StorageManager::class.java)
        val list = StorageManager::class.java.getMethod("getVolumes").invoke(sm) as List<*>
        return list.filterNotNull().map(::Volume)
    }

    private fun privilegedPm(): PackageManager {
        var base: Context = app
        while (base is ContextWrapper) base = base.baseContext
        val ipm = Class.forName("android.content.pm.IPackageManager")
        val remote = Class.forName("android.content.pm.IPackageManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(SystemServiceHelper.getSystemService("package")))
        return Class.forName("android.app.ApplicationPackageManager")
            .getDeclaredConstructor(Class.forName("android.app.ContextImpl"), ipm)
            .apply { isAccessible = true }
            .newInstance(base, answeringAdminCheck(ipm, remote!!)) as PackageManager
    }

    /**
     * The framework asks whether each app is a device admin, which needs MANAGE_USERS. The shell
     * identity lacks that, so answer it from the public API. The system checks again on every move.
     */
    private fun answeringAdminCheck(ipm: Class<*>, remote: Any): Any {
        val admins = app.getSystemService(DevicePolicyManager::class.java)
            .activeAdmins.orEmpty().mapTo(HashSet()) { it.packageName }
        return Proxy.newProxyInstance(ipm.classLoader, arrayOf(ipm)) { _, method, args ->
            if (method.name == "isPackageDeviceAdminOnAnyUser") args[0] in admins
            else unwrap { method.invoke(remote, *(args ?: emptyArray())) }
        }
    }

    /** Asks the phone where each app may go. One instance per refresh; not meant to be kept. */
    inner class Session {
        private val pm = privilegedPm()
        private val candidates = PackageManager::class.java
            .getMethod("getPackageCandidateVolumes", ApplicationInfo::class.java)

        fun targets(info: ApplicationInfo): List<Volume> =
            unwrap { candidates.invoke(pm, info) as List<*> }.filterNotNull().map(::Volume)
                .filter { isSafeTarget(it.primaryPhysical, Build.VERSION.SDK_INT, Build.MANUFACTURER) }

        fun cardFor(info: ApplicationInfo): Volume? = targets(info).firstOrNull { !it.isPhone && it.writable }

        /** Returns null on success, otherwise why it failed. */
        suspend fun move(pkg: String, toCard: Boolean, onProgress: (Int) -> Unit): String? {
            val info = pm.getApplicationInfo(pkg, 0)
            // Resolved at the last moment: the card may have gone since the list was drawn
            val target = targets(info).firstOrNull { if (toCard) !it.isPhone && it.writable else it.isPhone }
                ?: return if (toCard) "The phone no longer offers the SD card for this app" else "The phone won't take this app back"
            val moveId = unwrap {
                PackageManager::class.java.getMethod("movePackage", String::class.java, target.raw.javaClass)
                    .invoke(pm, pkg, target.raw) as Int
            }
            val getStatus = PackageManager::class.java.getMethod("getMoveStatus", Int::class.javaPrimitiveType)
            while (true) {
                val status = unwrap { getStatus.invoke(pm, moveId) as Int }
                if (status < 0 || status > 100) return moveError(status)
                onProgress(status)
                delay(400)
            }
        }
    }

    companion object {
        inline fun <T> unwrap(block: () -> T): T = try {
            block()
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }

        fun shell(vararg argv: String): Pair<Int, String> {
            val process = IShizukuService.Stub.asInterface(Shizuku.getBinder()).newProcess(argv, null, null)
            val out = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).bufferedReader().use { it.readText() }
            val err = ParcelFileDescriptor.AutoCloseInputStream(process.errorStream).bufferedReader().use { it.readText() }
            return process.waitFor() to (out + err)
        }
    }
}
