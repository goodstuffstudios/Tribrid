package moe.shizuku.manager.sd

import android.content.pm.PackageInfo

/** Order is the order of the tabs. */
enum class Verdict { READY, NEEDS_FORCE, ON_SD, LOCKED }

enum class LockReason { SYSTEM, DEVICE_ADMIN, SELF, PHONE_REFUSES }

/** Things that stop working until the card is mounted again. */
enum class Caution(val text: String) {
    KEYBOARD("keyboard"),
    WALLPAPER("live wallpaper"),
    ACCESSIBILITY("accessibility service"),
    ACCOUNT("account sign-in"),
    SYNC("background sync"),
    WIDGET("home screen widgets"),
    BOOT("starting at boot"),
}

data class Classification(val verdict: Verdict, val lock: LockReason? = null)

/** On an adopted card, or in the container Samsung and older Androids use on portable cards. */
fun isOnCard(sourceDir: String, externalFlag: Boolean) =
    externalFlag || sourceDir.startsWith("/mnt/expand/") || sourceDir.startsWith("/mnt/asec/")

/**
 * [platformAccepts] is the phone's own answer to "may this app go on the card?", or null when it
 * can't be asked (no card, or the service isn't running). It outranks the generic Android rules.
 */
fun classify(
    onCard: Boolean,
    installLocation: Int,
    isSystem: Boolean,
    isSelf: Boolean,
    isDeviceAdmin: Boolean,
    forceAllow: Boolean,
    platformAccepts: Boolean?,
): Classification {
    val optedIn = installLocation == PackageInfo.INSTALL_LOCATION_AUTO ||
        installLocation == PackageInfo.INSTALL_LOCATION_PREFER_EXTERNAL
    return when {
        isSystem -> Classification(Verdict.LOCKED, LockReason.SYSTEM)
        isSelf -> Classification(Verdict.LOCKED, LockReason.SELF)
        onCard -> Classification(Verdict.ON_SD)
        platformAccepts == true -> Classification(Verdict.READY)
        isDeviceAdmin -> Classification(Verdict.LOCKED, LockReason.DEVICE_ADMIN)
        !optedIn && !forceAllow -> Classification(Verdict.NEEDS_FORCE)
        platformAccepts == false -> Classification(Verdict.LOCKED, LockReason.PHONE_REFUSES)
        else -> Classification(Verdict.READY)
    }
}

/** Codes from PackageManager.MOVE_*; null means success. */
fun moveError(status: Int): String? = when (status) {
    -100 -> null
    -1 -> "Not enough free space at the destination"
    -2 -> "App is no longer installed"
    -3 -> "System apps can't be moved"
    -4 -> "This app is copy-protected and can't be moved"
    -5 -> "The phone rejected that destination"
    -6 -> "Android couldn't complete the move. Check the card and try again"
    -7 -> "Another install or move is still running"
    -8 -> "App is an active device admin. Turn that off first"
    -9 -> "This phone doesn't allow apps on internal storage"
    -10 -> "Unlock every user profile, then try again"
    else -> "Move failed (code $status)"
}

/**
 * On Android 11+ a "primary physical" volume resolves to null inside the system server, and asking
 * for a move to it restarts the phone. Samsung keeps its own working implementation.
 */
fun isSafeTarget(primaryPhysical: Boolean, sdk: Int, manufacturer: String) =
    !primaryPhysical || sdk < 30 || manufacturer.equals("samsung", ignoreCase = true)
