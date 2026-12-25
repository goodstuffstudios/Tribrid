package moe.shizuku.manager.files

import java.io.File
import moe.shizuku.manager.sd.appPartition
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base get() = tmp.root.canonicalPath.replace('\\', '/')
    /** Two "storages" side by side, so moves between them can't take the rename shortcut in counting. */
    private val engine by lazy { FileEngine { p -> listOf("$base/a", "$base/b").firstOrNull { p == it || p.startsWith("$it/") } } }

    private fun file(path: String, text: String = path) = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(1_600_000_000_000) }
    private fun run(op: Op, from: List<File>, to: File?, conflict: Conflict = Conflict.KEEP_BOTH): Progress {
        assertNull(engine.start(op, from.map { it.path }, to?.path, conflict))
        while (engine.progress.running) Thread.sleep(5)
        return engine.progress
    }
    private fun parts() = tmp.root.walk().filter { it.name.startsWith(".tribrid-part-") }.count()

    @Test fun copiesATreeAndKeepsDates() {
        file("a/x/one.txt"); file("a/x/deep/two.txt"); val b = File(tmp.root, "b").apply { mkdir() }
        val p = run(Op.COPY, listOf(File(tmp.root, "a/x")), b)
        assertEquals(2, p.done); assertEquals(0, p.failed)
        assertEquals("a/x/deep/two.txt", File(b, "x/deep/two.txt").readText())
        assertEquals(1_600_000_000_000, File(b, "x/one.txt").lastModified())
        assertTrue(File(tmp.root, "a/x/one.txt").exists()); assertEquals(0, parts())
    }

    @Test fun copyBesideItselfNeverOverwrites() {
        val f = file("a/p.jpg", "original")
        run(Op.COPY, listOf(f), f.parentFile, Conflict.REPLACE)
        assertEquals("original", f.readText()); assertEquals("original", File(f.parentFile, "p (1).jpg").readText())
    }

    @Test fun moveOntoItselfLeavesItAlone() {
        val f = file("a/p.jpg", "original")
        run(Op.MOVE, listOf(f), f.parentFile, Conflict.REPLACE)
        assertEquals("original", f.readText())
    }

    @Test fun conflictsDoWhatWasChosen() {
        val src = file("a/n.txt", "new"); val old = file("b/n.txt", "old")
        assertEquals(1, run(Op.MOVE, listOf(src), old.parentFile, Conflict.SKIP).skipped)
        assertTrue(src.exists()); assertEquals("old", old.readText())
        run(Op.COPY, listOf(src), old.parentFile, Conflict.KEEP_BOTH)
        assertEquals("new", File(old.parentFile, "n (1).txt").readText()); assertEquals("old", old.readText())
        run(Op.COPY, listOf(src), old.parentFile, Conflict.REPLACE)
        assertEquals("new", old.readText())
    }

    @Test fun mergingAMoveKeepsWhatWasSkipped() {
        file("a/x/same.txt", "new"); file("a/x/extra.txt"); file("b/x/same.txt", "old")
        run(Op.MOVE, listOf(File(tmp.root, "a/x")), File(tmp.root, "b"), Conflict.SKIP)
        assertEquals("new", File(tmp.root, "a/x/same.txt").readText())
        assertEquals("old", File(tmp.root, "b/x/same.txt").readText())
        assertTrue(File(tmp.root, "b/x/extra.txt").exists()); assertFalse(File(tmp.root, "a/x/extra.txt").exists())
    }

    @Test fun refusesDangerousTargets() {
        file("a/.android_secure/app.asec"); file("a/Android/data/x/y"); file("a/x/in/f"); File(tmp.root, "b").mkdir()
        fun refused(op: Op, from: String, to: String? = null) = assertNotNull(engine.start(op, listOf("$base/$from"), to?.let { "$base/$it" }, Conflict.REPLACE))
        refused(Op.DELETE, "a"); refused(Op.DELETE, "a/.android_secure"); refused(Op.MOVE, "a/.android_secure/app.asec", "b")
        refused(Op.DELETE, "a/x/../.android_secure"); refused(Op.DELETE, "a/Android"); refused(Op.MOVE, "a/Android/data", "b")
        refused(Op.COPY, "a/x", "a/x/in"); refused(Op.COPY, "a/x", "a/.android_secure"); refused(Op.DELETE, "elsewhere")
        assertNotNull(engine.rename("$base/a/Android", "z")); assertNotNull(engine.rename("$base/a/x", "../z")); assertNotNull(engine.makeFolder("$base/a", ".."))
        assertTrue(File(tmp.root, "a/.android_secure/app.asec").exists())
    }

    @Test fun deletesOnlyWhatWasChosen() {
        file("a/x/1"); file("a/x/y/2"); val keep = file("a/keep")
        assertEquals(2, run(Op.DELETE, listOf(File(tmp.root, "a/x")), null).done)
        assertFalse(File(tmp.root, "a/x").exists()); assertTrue(keep.exists())
    }

    @Test fun addsUpEverythingOnce() {
        file("a/x/1", "12345"); file("a/x/y/2", "123"); file("a/3", "1")
        file("a/small.APK", "")
        val (folders, big, installers) = engine.scan("$base/a", worth = 4, most = 1)
        assertEquals(listOf("small.APK"), installers.map { it.name })
        assertEquals(mapOf("$base/a" to 9L, "$base/a/x" to 8L), folders.associate { it.path to it.size })
        assertEquals(listOf("1"), big.map { it.name })
    }

    @Test fun orphansAreOnlyFoldersNobodyKnows() = assertEquals(listOf("/d/gone.app"),
        moe.shizuku.manager.space.orphans(listOf("/d/gone.app", "/d/still.here", "/d/.Trash", "/d/notapackage"), setOf("still.here")))

    @Test fun readsSystemPartitions() {
        val df = "Filesystem 1K-blocks Used Available Use% Mounted on\n/dev/block/dm-5 4904728 4904728 0 100% /\n/dev/block/dm-6 1842912 1842912 0 100% /product\ntmpfs 9 9 0 1% /dev"
        assertEquals(listOf("/system", "/product"), moe.shizuku.manager.space.systemParts(df).map { it.detail })
    }

    @Test fun onlyFinishedFilesMoveByThemselves() {
        val now = 10_000_000L; val old = now - 700_000
        val all = listOf(Entry("/a/ok.mp4", false, 5, old), Entry("/a/new.mp4", false, 5, now - 1000), Entry("/a/empty.mp4", false, 0, old),
            Entry("/a/.hidden.mp4", false, 5, old), Entry("/a/x.mp4.part", false, 5, old), Entry("/a/dir", true, 0, old), Entry("/a/p.jpg", false, 5, old), Entry("/a/t.txt", false, 5, old))
        val mime = { p: String -> when (p.substringAfterLast('.')) { "mp4" -> "video/mp4"; "jpg" -> "image/jpeg"; else -> "text/plain" } }
        fun names(k: Kind) = ready(all, k, now, mime).map { it.name }
        assertEquals(listOf("ok.mp4"), names(Kind.VIDEOS)); assertEquals(listOf("ok.mp4", "p.jpg"), names(Kind.MEDIA)); assertEquals(listOf("ok.mp4", "p.jpg", "t.txt"), names(Kind.ALL))
    }

    @Test fun findsNamesBelow() {
        file("a/x/Holiday.jpg"); file("a/other.txt")
        assertEquals(listOf("Holiday.jpg"), engine.search("$base/a", "holi").map { it.name })
    }

    @Test fun knowsVolumesAndNames() {
        assertEquals("/storage/emulated/0", volumeOf("/storage/emulated/0/DCIM")); assertEquals("/storage/EC26-18CE", volumeOf("/storage/EC26-18CE"))
        assertNull(volumeOf("/storage")); assertNull(volumeOf("/storage/emulated")); assertNull(volumeOf("/data/x"))
        assertEquals("a.tar (1).gz", freeName("a.tar.gz", false) { it == "a.tar.gz" }); assertEquals(".x (1)", freeName(".x", false) { it == ".x" })
    }

    @Test fun findsThePartitionThatHoldsApps() {
        val info = """
            90 32 179:1 / /mnt/media_rw/EC26-18CE rw - exfat (null) rw
            91 32 179:2 / /mnt/media_rw/EC27-F3CE rw - exfat (null) rw
            92 32 179:2 /.android_secure /mnt/secure/asec rw - exfat (null) rw
        """.trimIndent()
        assertEquals("EC27-F3CE", appPartition(info)); assertNull(appPartition(info.lines().take(2).joinToString("\n")))
    }
}
