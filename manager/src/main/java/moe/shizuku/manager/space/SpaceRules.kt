package moe.shizuku.manager.space

import moe.shizuku.manager.files.Folder

data class AppSpace(val pkg: String, val label: String, val code: Long, val data: Long, val cache: Long) {
    val total get() = code + data + cache
}

/** An app Android remembers although its program files, which were on a card, are gone. */
data class Ghost(val pkg: String, val label: String, val files: Long)

data class Part(val name: String, val detail: String, val bytes: Long)

data class Phone(
    val flash: Long, val total: Long, val free: Long, val apps: List<AppSpace>, val ghosts: List<Ghost>, val system: List<Part>,
    /** Files outside the folders Android already counts as part of each app. */
    val files: Long,
) {
    val code = apps.sumOf { it.code }
    val data = apps.sumOf { it.data }
    val cache = apps.sumOf { it.cache }
    val ghostFiles = ghosts.sumOf { it.files }
    /** What is in use but belongs to nothing above. No app may look inside. */
    val hidden = (total - free - code - data - cache - files - ghostFiles).coerceAtLeast(0)
    /** The rest of the memory chip, outside the part that holds apps and files. */
    val os = (flash - total).coerceAtLeast(0)
}

/**
 * Folders under Android/data, obb and media whose app is unknown to Android. [known] must include apps that
 * are only missing from a card: their folders still belong to someone.
 */
fun orphans(names: List<String>, known: Set<String>): List<String> =
    names.filter { path -> path.substringAfterLast('/').let { '.' in it && !it.startsWith(".") && it !in known } }

/** Shared files minus Android/data and Android/obb, which are counted with their apps. */
fun ownFiles(folders: Map<String, Folder>, root: String): Long =
    ((folders[root]?.size ?: 0) - (folders["$root/Android/data"]?.size ?: 0) - (folders["$root/Android/obb"]?.size ?: 0)).coerceAtLeast(0)

/** Readable system partitions from `df -k`, largest first. */
fun systemParts(df: String): List<Part> {
    val names = mapOf("/" to ("Android and Samsung apps" to "/system"), "/product" to ("Google apps" to "/product"), "/vendor" to ("Hardware drivers" to "/vendor"),
        "/system_ext" to ("System extensions" to "/system_ext"), "/prism" to ("Carrier and region extras" to "/prism"), "/cache" to ("Update workspace" to "/cache"))
    return df.lineSequence().map { it.trim().split(Regex("\\s+")) }.filter { it.size >= 6 }.mapNotNull { c ->
        val (name, path) = names[c.last()] ?: return@mapNotNull null
        Part(name, path, (c[1].toLongOrNull() ?: return@mapNotNull null) * 1024)
    }.distinctBy { it.detail }.sortedByDescending { it.bytes }.toList()
}
