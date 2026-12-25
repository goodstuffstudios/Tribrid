package moe.shizuku.manager.remove

/** How risky it is to remove an app that came with the phone, as the Universal Android Debloater community rates it. */
enum class Level(val label: String, val meaning: String) {
    RECOMMENDED("Recommended", "Usually safe to remove. You may still lose a feature you like."),
    ADVANCED("Advanced", "Breaks minor or rarely used features."),
    EXPERT("Expert", "Breaks common, important features. The phone itself should keep working."),
    UNRATED("Not rated", "Nobody has rated this one, so its risk is unknown."),
    UNSAFE("Unsafe", "Can break vital parts of Android. The phone may not start again without a factory reset, which erases everything on it."),
}

data class Rating(val level: Level, val neededBy: List<String>, val about: String)

/** One app per line: package, level, packages that need it, description. */
fun parseRatings(lines: Sequence<String>, wanted: (String) -> Boolean): Map<String, Rating> = lines.mapNotNull { line ->
    val f = line.split('\t')
    if (f.size != 4 || !wanted(f[0])) return@mapNotNull null
    val level = Level.entries.firstOrNull { it.label == f[1] } ?: return@mapNotNull null
    f[0] to Rating(level, f[2].split(' ').filter { it.isNotEmpty() }, f[3].replace("\\n", "\n"))
}.toMap()

data class RemovableApp(
    val pkg: String, val label: String, val system: Boolean, val installed: Boolean, val updated: Boolean, val rating: Rating?,
    /** Why it can't be removed, or null if it can. */
    val blocked: String?,
    val advice: Advice? = null,
) {
    val level get() = rating?.level ?: Level.UNRATED
}

/**
 * Commands for `pm`. An app that came with the phone is only removed for this user: its original stays in the
 * read-only system, which is what makes putting it back possible.
 */
/**
 * [oneByOne] = whether this Android takes back the updates of a single app. Older ones ignore the name and do it
 * to every preinstalled app; there, uninstalling an updated app for everyone takes back just its updates.
 */
fun removeCommands(app: RemovableApp, user: String, keepData: Boolean, dropUpdates: Boolean, oneByOne: Boolean): List<List<String>> = buildList {
    if (!app.system) return listOf(listOf("uninstall", "--user", user, app.pkg))
    if (dropUpdates && app.updated) add(if (oneByOne) listOf("uninstall-system-updates", app.pkg) else listOf("uninstall") + (if (keepData) listOf("-k") else emptyList()) + app.pkg)
    add(listOf("uninstall") + (if (keepData) listOf("-k") else emptyList()) + listOf("--user", user, app.pkg))
}

/** From the list of commands in `pm help`. */
fun dropsUpdatesOneByOne(help: String) = Regex("uninstall-system-updates +\\[").containsMatchIn(help)

fun restoreCommand(pkg: String, user: String) = listOf("install-existing", "--user", user, pkg)

/** Installed apps that need one of [chosen] and aren't being removed with it. */
fun leftBehind(chosen: List<RemovableApp>, all: List<RemovableApp>): Map<RemovableApp, List<RemovableApp>> {
    val going = chosen.mapTo(HashSet()) { it.pkg }
    val here = all.filter { it.installed && it.pkg !in going }.associateBy { it.pkg }
    return chosen.associateWith { it.rating?.neededBy.orEmpty().mapNotNull(here::get) }.filterValues { it.isNotEmpty() }
}

/** For a computer, in case the phone no longer starts properly. */
fun rescueLine(pkg: String, user: String) = "adb shell cmd package install-existing --user $user $pkg"

/** A verdict for one phone model, from assets/phones/<model>.tsv. */
data class Advice(val remove: Boolean, val why: String)

/** One app per line: package, "remove" or "keep", reason. Lines starting with # are comments. */
fun parseAdvice(lines: Sequence<String>): Map<String, Advice> = lines.filter { !it.startsWith("#") }.mapNotNull { line ->
    val f = line.split('\t')
    if (f.size != 3 || f[1] !in setOf("remove", "keep")) null else f[0] to Advice(f[1] == "remove", f[2])
}.toMap()
