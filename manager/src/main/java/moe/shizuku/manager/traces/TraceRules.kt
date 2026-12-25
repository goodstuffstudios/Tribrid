package moe.shizuku.manager.traces

enum class Why(val text: String) {
    CARD("Its program was on an SD card that was taken out or formatted"),
    KEPT("Uninstalled, but its data was kept"),
    PROFILE("Not installed for you, but it is in another profile, like Secure Folder or a second copy of the app"),
    ARCHIVED("Archived by Android to save space. It can be downloaded again with its data"),
}

/** An app Android still has a record of, though it can't be opened or uninstalled the normal way. */
data class Trace(val pkg: String, val label: String, val why: Why, /** Folders it left in shared storage. */ val folders: List<String> = emptyList())

/** Null = not a leftover. Preinstalled apps aren't either: the uninstaller can put those back. */
fun whyLeft(present: Boolean, system: Boolean, installed: Boolean, programThere: Boolean, archived: Boolean): Why? = when {
    present || system -> null
    archived -> Why.ARCHIVED
    installed -> if (programThere) null else Why.CARD
    programThere -> Why.PROFILE
    else -> Why.KEPT
}

/**
 * Commands for `pm`, tried until the record is gone. "uninstall --user" can't remove these: it answers "not installed for 0".
 * Without a user it is about the whole phone, and that takes the record along.
 */
fun removeTrace(pkg: String, user: String) = listOf(listOf("uninstall", pkg), listOf("uninstall", "--user", user, pkg))

enum class Verdict { NEW, UPDATE, TRACE, OLDER, OTHER_MAKER }

/** What happens when an app file is installed. */
fun verdict(trace: Boolean, installed: Long?, file: Long, sameMaker: Boolean?): Verdict = when {
    trace -> Verdict.TRACE
    installed == null -> Verdict.NEW
    sameMaker == false -> Verdict.OTHER_MAKER
    file < installed -> Verdict.OLDER
    else -> Verdict.UPDATE
}
