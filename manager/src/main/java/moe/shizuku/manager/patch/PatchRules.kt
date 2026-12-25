package moe.shizuku.manager.patch

/**
 * Installs every APK in [dir] as one app. The files are piped in, because the system may not read them
 * where they are. Prints "Success" at the end if it worked.
 */
fun installScript(dir: String, from: String?): String {
    val q = "'" + dir.replace("'", "'\\''") + "'"
    val installer = from?.takeIf { Regex("[A-Za-z0-9_.]+").matches(it) }?.let { " -i $it" }.orEmpty()
    return "cd $q || exit 1; id=\$(pm install-create -r$installer | sed 's/[^0-9]//g'); [ -n \"\$id\" ] || exit 1; " +
        "for f in *.apk; do cat \"\$f\" | pm install-write -S \$(stat -c %s \"\$f\") \$id \"\$f\" - >/dev/null || { pm install-abandon \$id; exit 1; }; done; " +
        "pm install-commit \$id"
}

/** Software that only online games carry, to catch cheating. Changing those games gets accounts banned. */
private val ONLINE = Regex("lib(tersafe|tprt|anogs|tp2|gcloud|xigncode|battleye|easyanticheat|eac|nmss|nesec|appguard|cocos_nprotect|mrpcs|ngs|gameguard).*\\.so", RegexOption.IGNORE_CASE)
private val ONLINE_MAKERS = listOf("com.supercell.", "com.tencent.", "com.miHoYo.", "com.HoYoverse.", "com.garena.", "com.pubg.", "com.activision.callofduty.", "com.riotgames.", "com.roblox.", "com.niantic", "com.epicgames.")

/** [files] = the names inside the app's APKs. */
fun isOnlineGame(pkg: String, files: Sequence<String>) =
    ONLINE_MAKERS.any { pkg.startsWith(it, true) } || files.any { ONLINE.matches(it.substringAfterLast('/')) }

/** Whether a module's own list of apps covers this one. No list means it doesn't say. */
fun madeFor(scope: List<String>, pkg: String) = scope.isEmpty() || pkg in scope

fun safePackage(pkg: String) = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+").matches(pkg)

/** Room for a copy of the original, the patched files, and the installed app. */
fun spaceNeeded(apkBytes: Long) = apkBytes * 3 + 100_000_000
