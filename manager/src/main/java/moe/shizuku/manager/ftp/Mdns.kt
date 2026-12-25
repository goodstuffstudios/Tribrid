package moe.shizuku.manager.ftp

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * The small part of multicast DNS (RFC 6762) that lets others find this phone by name, like tribrid.local.
 * Android announces services this way too, but always under a random name.
 */
object Mdns {
    const val A = 1; const val PTR = 12; const val TXT = 16; const val AAAA = 28; const val SRV = 33; const val NSEC = 47; const val ANY = 255
    const val SERVICE = "_ftp._tcp.local"

    data class Question(val name: String, val type: Int, val unicast: Boolean)
    data class Message(val id: Int, val answer: Boolean, val questions: List<Question>, /** Addresses given, by name. */ val addresses: List<Pair<String, List<Byte>>>)

    fun parse(b: ByteArray, length: Int): Message? = runCatching {
        val d = ByteBuffer.wrap(b, 0, length)
        val id = d.short.toInt() and 0xffff
        val flags = d.short.toInt()
        val n = IntArray(4) { d.short.toInt() and 0xffff }
        val questions = List(n[0]) { val name = name(d); val t = d.short.toInt() and 0xffff; Question(name, t, d.short.toInt() and 0x8000 != 0) }
        val found = ArrayList<Pair<String, List<Byte>>>()
        repeat(n[1] + n[2] + n[3]) {
            val name = name(d)
            val type = d.short.toInt() and 0xffff
            d.short; d.int
            val data = ByteArray(d.short.toInt() and 0xffff).also { d.get(it) }
            if (type == A && data.size == 4) found += name to data.toList()
        }
        Message(id, flags and 0x8000 != 0, questions, found)
    }.getOrNull()

    private fun name(d: ByteBuffer): String {
        val out = StringBuilder()
        var back = -1
        var jumps = 0
        while (true) {
            val n = d.get().toInt() and 0xff
            if (n == 0) break
            if (n and 0xc0 == 0xc0) {
                val to = (n and 0x3f shl 8) or (d.get().toInt() and 0xff)
                if (back < 0) back = d.position()
                require(++jumps < 20)
                d.position(to)
                continue
            }
            if (out.isNotEmpty()) out.append('.')
            out.append(String(ByteArray(n).also { d.get(it) }, Charsets.UTF_8))
            require(out.length < 1000)
        }
        if (back >= 0) d.position(back)
        return out.toString()
    }

    private fun DataOutputStream.name(s: String) {
        for (part in s.split('.')) part.toByteArray().let { writeByte(it.size); write(it) }
        writeByte(0)
    }

    private fun DataOutputStream.record(name: String, type: Int, shared: Boolean, ttl: Int, data: DataOutputStream.() -> Unit) {
        name(name); writeShort(type); writeShort(if (shared) 1 else 0x8001); writeInt(ttl)
        val raw = ByteArrayOutputStream().also { DataOutputStream(it).data() }.toByteArray()
        writeShort(raw.size); write(raw)
    }

    fun ask(host: String): ByteArray = ByteArrayOutputStream().also { o ->
        DataOutputStream(o).run { writeShort(0); writeShort(0); writeShort(1); writeShort(0); writeShort(0); writeShort(0); name(host); writeShort(ANY); writeShort(1) }
    }.toByteArray()

    /** What to say to [m], or null if it isn't about this phone. [host] = tribrid.local. [direct] = to someone who isn't a full mDNS client. */
    fun reply(m: Message, host: String, address: ByteArray, port: Int, direct: Boolean): ByteArray? {
        if (m.answer) return null
        val service = "${host.substringBefore('.')}.$SERVICE"
        val kinds = LinkedHashSet<Int>()
        for (q in m.questions) {
            if (q.name.equals(host, true)) { if (q.type == A || q.type == ANY) kinds += A; if (q.type == AAAA) kinds += NSEC }
            if (q.name.equals(SERVICE, true) && (q.type == PTR || q.type == ANY)) kinds += listOf(PTR, SRV, TXT, A)
            if (q.name.equals(service, true)) kinds += listOf(SRV, TXT, A)
        }
        return if (kinds.isEmpty()) null else message(kinds, host, address, port, if (direct) 10 else 120, m.takeIf { direct })
    }

    /** Tells everyone, or with [ttl] = 0 that it is over. */
    fun announce(host: String, address: ByteArray, port: Int, ttl: Int = 120) = message(linkedSetOf(A, PTR, SRV, TXT), host, address, port, ttl, null)

    private fun message(kinds: Set<Int>, host: String, address: ByteArray, port: Int, ttl: Int, to: Message?): ByteArray {
        val o = ByteArrayOutputStream()
        val service = "${host.substringBefore('.')}.$SERVICE"
        DataOutputStream(o).run {
            writeShort(to?.id ?: 0); writeShort(0x8400); writeShort(to?.questions?.size ?: 0); writeShort(kinds.size); writeShort(0); writeShort(0)
            to?.questions?.forEach { name(it.name); writeShort(it.type); writeShort(1) }
            val shared = to != null // plain DNS clients don't know the "only one" mark
            for (k in kinds) when (k) {
                A -> record(host, A, shared, ttl) { write(address) }
                // There is no IPv6 address, so nobody has to wait for one
                NSEC -> record(host, NSEC, shared, ttl) { name(host); writeByte(0); writeByte(1); writeByte(0x40) }
                PTR -> record(SERVICE, PTR, true, ttl) { name(service) }
                SRV -> record(service, SRV, shared, ttl) { writeShort(0); writeShort(0); writeShort(port); name(host) }
                TXT -> record(service, TXT, shared, ttl) { writeByte(0) }
            }
        }
        return o.toByteArray()
    }
}
