package moe.shizuku.manager.backup

/** Kept in the folder names, so backups can be recognised on any phone and by people. */
data class AppBackup(val path: String, val pkg: String, val label: String, val name: String, val parts: Set<String>)

const val APP = "app"
val FILE_PARTS = listOf("data", "obb", "media")
/** A backup carries this until it is complete, so half of one is never offered for restoring. */
const val UNFINISHED = " unfinished"

/** A name that phones and exFAT cards both accept. */
fun safeName(text: String) = text.map { if (it < ' ' || it in "\\/:*?\"<>|()") ' ' else it }.joinToString("").replace(Regex(" +"), " ").trim().trimEnd('.').take(60).trim()

fun folderFor(label: String, pkg: String) = "${safeName(label).ifEmpty { "App" }} ($pkg)"

/** Label and package from a folder made by [folderFor], or null for any other folder. */
fun readFolder(name: String): Pair<String, String>? =
    Regex("(.+) \\(([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)\\)").matchEntire(name)?.let { it.groupValues[1] to it.groupValues[2] }
