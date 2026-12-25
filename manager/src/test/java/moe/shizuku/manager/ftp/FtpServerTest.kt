package moe.shizuku.manager.ftp

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import moe.shizuku.manager.files.Entry
import moe.shizuku.manager.files.FileEngine
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FtpServerTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var server: FtpServer
    private lateinit var a: File
    private lateinit var b: File

    private inner class Disk : Store {
        val engine = FileEngine { p -> temp.root.canonicalPath.replace('\\', '/').takeIf { p.startsWith(it) } }
        fun check(s: String?) { if (s != null) throw IOException(s) }
        override fun list(path: String) = engine.list(path)
        override fun stat(path: String) = File(path).takeIf { it.exists() }?.let { Entry(path, it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified()) }
        override fun read(path: String, from: Long) = File(path).inputStream().also { it.skip(from) }
        override fun write(path: String, from: Long): java.io.OutputStream {
            check(engine.whyNotWrite(path))
            val f = RandomAccessFile(path, "rw")
            if (from >= 0) f.setLength(from)
            f.seek(f.length())
            return object : java.io.OutputStream() {
                override fun write(x: Int) = f.write(x)
                override fun write(x: ByteArray, o: Int, n: Int) = f.write(x, o, n)
                override fun close() = f.close()
            }
        }
        override fun remove(path: String) = check(engine.remove(path))
        override fun makeFolder(path: String) = check(engine.makeFolder(path.substringBeforeLast('/'), path.substringAfterLast('/')))
        override fun move(from: String, to: String) = check(engine.moveTo(from, to))
        override fun setTime(path: String, time: Long) { File(path).setLastModified(time) }
    }

    private inner class Client {
        val s = Socket(InetAddress.getLoopbackAddress(), server.port).apply { soTimeout = 20_000 }
        val r = s.getInputStream().bufferedReader()
        init { assertTrue(answer().startsWith("220")) }
        fun answer(): String { val first = r.readLine() ?: return "closed"; if (first.length < 4 || first[3] != '-') return first; val all = StringBuilder(first); while (true) { val l = r.readLine(); all.append('\n').append(l); if (l.startsWith(first.take(3) + " ")) return all.toString() } }
        fun ask(line: String): String { s.getOutputStream().write((line + "\r\n").toByteArray()); return answer() }
        fun login() = apply { ask("USER tribrid"); assertTrue(ask("PASS secret1").startsWith("230")) }
        fun open(): Socket { val m = Regex("\\|\\|\\|(\\d+)\\|").find(ask("EPSV"))!!; return Socket(InetAddress.getLoopbackAddress(), m.groupValues[1].toInt()) }
        fun get(line: String): Pair<String, ByteArray> { val d = open(); val f = ask(line); if (!f.startsWith("150")) return f to ByteArray(0); val got = d.getInputStream().readBytes(); return answer() to got }
        fun put(line: String, data: ByteArray): String { val d = open(); val f = ask(line); if (!f.startsWith("150")) return f; d.getOutputStream().write(data); d.close(); return answer() }
        fun text(line: String) = String(get(line).second)
    }

    @Before fun up() {
        a = temp.newFolder("music"); b = temp.newFolder("docs")
        File(b, "note.txt").writeText("hello")
        server = FtpServer(FtpConfig(0, "tribrid", "secret1", listOf(Share("Music", a.path.replace('\\', '/')), Share("Docs", b.path.replace('\\', '/'), true), Share("Gone", temp.root.path + "/nope"))), Disk())
        server.start()
    }
    @After fun down() = server.stop()

    @Test fun nothingWithoutTheRightPassword() {
        val c = Client()
        assertTrue(c.ask("PWD").startsWith("530"))
        c.ask("USER tribrid"); assertTrue(c.ask("PASS wrong").startsWith("530")); assertTrue(c.ask("LIST").startsWith("530"))
    }

    @Test fun guessingIsStopped() {
        val c = Client()
        repeat(6) { c.ask("USER tribrid"); c.ask("PASS no$it") }
        c.ask("USER tribrid"); assertTrue(c.ask("PASS secret1").startsWith("421"))
    }

    @Test fun showsEachSharedFolderAndNothingElse() {
        val c = Client().login()
        val top = c.text("LIST -la")
        assertTrue(top, "Music" in top && "Docs" in top && "Gone" !in top)
        assertTrue(c.ask("CWD /Docs").startsWith("250"))
        assertTrue("size=5;" in c.text("MLSD") )
        assertEquals("note.txt\r\n", c.text("NLST"))
        for (bad in listOf("../../../..", "/../..")) { c.ask("CWD $bad"); assertEquals("257 \"/\"", c.ask("PWD")) }
        assertTrue(c.ask("CWD /music").startsWith("250")) // names ignore case
        assertTrue(c.ask("CWD /etc").startsWith("550"))
        assertTrue(c.get("RETR /../../docs/../../secret").first.startsWith("550"))
    }

    @Test fun sendsAndGetsBigFilesIntact() {
        val c = Client().login()
        val data = ByteArray(5_000_000) { (it * 31 + it / 7).toByte() }
        assertTrue(c.put("STOR /Music/ünï 歌 (1).bin", data).startsWith("226"))
        assertArrayEquals(data, File(a, "ünï 歌 (1).bin").readBytes())
        val (end, got) = c.get("RETR /Music/ünï 歌 (1).bin")
        assertTrue(end.startsWith("226")); assertArrayEquals(data, got)
        assertEquals("213 5000000", c.ask("SIZE /Music/ünï 歌 (1).bin"))
    }

    @Test fun carriesOnWhereItStopped() {
        val c = Client().login()
        c.put("STOR /Music/x", "abcdef".toByteArray())
        c.ask("REST 3"); assertEquals("def", String(c.get("RETR /Music/x").second))
        assertEquals("only once", "abcdef", String(c.get("RETR /Music/x").second))
        c.ask("REST 2"); c.put("STOR /Music/x", "ZZ".toByteArray()); assertEquals("abZZ", File(a, "x").readText())
        c.put("APPE /Music/x", "!".toByteArray()); assertEquals("abZZ!", File(a, "x").readText())
        c.ask("REST 99"); assertTrue(c.get("RETR /Music/x").first.startsWith("554"))
    }

    @Test fun readOnlyMeansReadOnly() {
        val c = Client().login()
        assertEquals("hello", String(c.get("RETR /Docs/note.txt").second))
        assertTrue(c.put("STOR /Docs/note.txt", ByteArray(3)).startsWith("550"))
        for (x in listOf("DELE /Docs/note.txt", "MKD /Docs/n", "RNFR /Docs/note.txt", "MFMT 20260101000000 /Docs/note.txt", "RMD /Docs")) assertTrue(x, c.ask(x).startsWith("55"))
        c.ask("RNFR /Music"); assertTrue(c.ask("RNTO /Docs/m").startsWith("503"))
        assertEquals("hello", File(b, "note.txt").readText())
    }

    @Test fun changesFoldersAndNames() {
        val c = Client().login()
        c.put("STOR /Music/x", "1".toByteArray()); c.put("STOR /Music/y", "2".toByteArray())
        assertTrue(c.ask("MKD /Music/new").startsWith("257")); assertTrue(c.ask("MKD /Music/new").startsWith("550"))
        c.ask("RNFR /Music/x"); assertTrue("never replaces", c.ask("RNTO /Music/y").startsWith("550")); assertEquals("2", File(a, "y").readText())
        c.ask("RNFR /Music/x"); assertTrue(c.ask("RNTO /Music/new/x").startsWith("250")); assertTrue(File(a, "new/x").exists())
        assertTrue("not empty", c.ask("RMD /Music/new").startsWith("550")); assertTrue(File(a, "new/x").exists())
        c.ask("DELE /Music/new/x"); assertTrue(c.ask("RMD /Music/new").startsWith("250"))
        assertTrue(c.ask("MFMT 20250102030405 /Music/y").startsWith("213")); assertEquals("213 20250102030405", c.ask("MDTM /Music/y"))
        assertTrue(c.ask("DELE /Music").startsWith("55")); assertTrue(a.exists())
    }

    @Test fun oldStyleConnectionsOnlyToTheClient() {
        val c = Client().login()
        val d = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val p = d.localPort
        assertTrue(c.ask("PORT 127,0,0,1,${p / 256},${p % 256}").startsWith("200"))
        assertTrue(c.ask("NLST /Docs").startsWith("150")); assertEquals("note.txt\r\n", d.accept().getInputStream().bufferedReader().readText()); assertTrue(c.answer().startsWith("226"))
        assertTrue(c.ask("PORT 10,0,0,9,${p / 256},${p % 256}").startsWith("501"))
        assertTrue(c.ask("PORT 127,0,0,1,0,22").startsWith("501"))
        assertTrue(c.ask("LIST").startsWith("425"))
    }

    @Test fun aFailedUploadLeavesTheOldFile() {
        val c = Client().login()
        c.put("STOR /Music/x", "keep".toByteArray())
        assertTrue(c.ask("STOR /Music/x").startsWith("425"))
        assertEquals("keep", File(a, "x").readText())
    }

    @Test fun manyAtOnce() {
        val done = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        List(8) { i -> Thread { val d = ByteArray(400_000) { (it + i).toByte() }; val c = Client().login(); c.put("STOR /Music/f$i", d); done += c.get("RETR /Music/f$i").second.contentEquals(d) }.apply { start() } }.forEach { it.join() }
        assertEquals(List(8) { true }, done.toList())
    }

    @Test fun parts() {
        assertEquals(listOf("a", "c"), resolve(listOf("a", "b"), "../c/./"))
        assertEquals("x y", withoutOptions("-la x y")); assertEquals("", withoutOptions("-a -l")); assertEquals("-", withoutOptions("-"))
        assertNull(parsePort("1,2,3,4,5")); assertNull(parsePort("1,2,3,4,5,256")); assertNull(parseLongPort("|1|evil.com|80|")); assertEquals(5000, parseLongPort("|1|127.0.0.1|5000|")!!.port)
        assertNull(parseFtpTime("2025")); assertEquals("20250102030405", ftpTime(parseFtpTime("20250102030405")!!))
        val l = listOf(Share("a b", "/storage/x\ty", true), Share("c", "/d")); assertEquals(l, readShares(writeShares(l)))
        assertTrue(goodName("tribrid-b2")); for (n in listOf("", "-a", "a.b", "A", "a b")) assertFalse(n, goodName(n))
    }

    @Test fun answersToItsName() {
        val ip = byteArrayOf(10, 1, 2, 3)
        val q = Mdns.parse(Mdns.ask("tribrid.local"), Mdns.ask("tribrid.local").size)!!
        val r = Mdns.reply(q, "tribrid.local", ip, 2121, false)!!
        val m = Mdns.parse(r, r.size)!!
        assertTrue(m.answer); assertEquals(listOf("tribrid.local" to ip.toList()), m.addresses)
        assertNull("not for me", Mdns.reply(q, "other.local", ip, 2121, false)); assertNull(Mdns.reply(m, "tribrid.local", ip, 2121, false))
        val s = Mdns.reply(Mdns.Message(7, false, listOf(Mdns.Question(Mdns.SERVICE, Mdns.PTR, false)), emptyList()), "tribrid.local", ip, 2121, true)!!
        assertEquals(7, Mdns.parse(s, s.size)!!.id); assertEquals(1, Mdns.parse(s, s.size)!!.addresses.size)
        assertNull(Mdns.parse(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, -64, 12), 14)) // points at itself
    }
}
