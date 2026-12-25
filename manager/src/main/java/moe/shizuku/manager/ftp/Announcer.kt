package moe.shizuku.manager.ftp

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** The networks a computer at home could be on: Wi-Fi, this phone's hotspot, USB and Bluetooth sharing, cable. Not mobile data or a VPN. */
private val HOME = Regex("(wlan|swlan|ap|softap|wifi|eth|rndis|usb|ncm|bt-pan)\\d.*|lo")

class Link(val face: NetworkInterface, val address: Inet4Address, val bits: Int) {
    fun holds(a: InetAddress): Boolean {
        val x = a.address
        if (x.size != 4) return false
        val y = address.address
        return (0 until bits).all { i -> (x[i / 8].toInt() xor y[i / 8].toInt()) shr (7 - i % 8) and 1 == 0 }
    }
}

fun isHome(own: InetAddress) = runCatching { NetworkInterface.getByInetAddress(own)?.name?.matches(HOME) }.getOrNull() == true

fun links(): List<Link> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.name.matches(HOME) && it.name != "lo" && it.isUp }.flatMap { f ->
        f.interfaceAddresses.mapNotNull { a -> (a.address as? Inet4Address)?.let { Link(f, it, a.networkPrefixLength.toInt()) } }
    }
}.getOrDefault(emptyList())

/** Answers for name.local on the local network, so the address stays the same when the numbers change. */
class Announcer(c: Context, private val name: String, private val port: Int, private val changed: (String, List<String>) -> Unit) : Thread("ftp name") {
    private val group = InetAddress.getByName("224.0.0.251")
    private val lock = c.getSystemService(WifiManager::class.java).createMulticastLock("tribrid ftp").apply { setReferenceCounted(false) }
    @Volatile private var over = false
    private var socket: MulticastSocket? = null
    private var host = "$name.local"
    private var now = emptyList<Link>()

    fun end() {
        over = true
        // Sending isn't allowed on the main thread
        Thread { socket?.let { s -> now.forEach { send(s, it, Mdns.announce(host, it.address.address, port, 0)) }; s.close() } }.start()
    }

    private fun send(s: MulticastSocket, on: Link, what: ByteArray, to: InetSocketAddress = InetSocketAddress(group, 5353)) {
        try {
            synchronized(s) { s.networkInterface = on.face; s.send(DatagramPacket(what, what.size, to)) }
        } catch (e: Exception) {
            if (!over) Log.w("Ftp", "can't announce on ${on.face.name}: ${e.message}")
        }
    }

    override fun run() {
        while (!over) {
            try {
                work()
            } catch (e: Exception) {
                if (over) break
                Log.w("Ftp", "name", e)
                changed("", links().map { it.address.hostAddress!! })
                sleep(15_000)
            }
        }
        runCatching { lock.release() }
    }

    private fun work() = MulticastSocket(null as java.net.SocketAddress?).use { s ->
        socket = s
        s.reuseAddress = true
        s.bind(InetSocketAddress(5353))
        s.timeToLive = 255
        lock.acquire()
        now = emptyList()
        val buffer = ByteArray(9000)
        var looked = 0L
        while (!over) {
            if (System.nanoTime() - looked > 10_000_000_000L || looked == 0L) { look(s); looked = System.nanoTime() }
            val p = DatagramPacket(buffer, buffer.size)
            s.soTimeout = 10_000
            try { s.receive(p) } catch (e: SocketTimeoutException) { continue }
            val m = Mdns.parse(buffer, p.length) ?: continue
            val mine = now.map { it.address.address.toList() }
            if (m.answer) {
                // Another phone already has this name
                if (host == "$name.local" && p.address !in now.map { it.address } && m.addresses.any { it.first.equals(host, true) && it.second !in mine }) {
                    host = "$name-2.local"
                    now = emptyList()
                    looked = 0
                }
                continue
            }
            val link = now.firstOrNull { it.holds(p.address) } ?: continue
            val direct = p.port != 5353
            val reply = Mdns.reply(m, host, link.address.address, port, direct) ?: continue
            if (direct || m.questions.any { it.unicast }) send(s, link, reply, InetSocketAddress(p.address, p.port))
            if (!direct) send(s, link, reply)
        }
    }

    /** Follows networks coming and going. A hotspot doesn't tell apps about that. */
    private fun look(s: MulticastSocket) {
        val found = links()
        fun key(l: List<Link>) = l.map { it.face.name to it.address }
        if (key(found) != key(now)) {
            for (l in found) if (key(now).none { it == l.face.name to l.address }) runCatching { s.leaveGroup(InetSocketAddress(group, 5353), l.face) }.let { runCatching { s.joinGroup(InetSocketAddress(group, 5353), l.face) } }
            now = found
            for (l in now) { send(s, l, Mdns.ask(host)); send(s, l, Mdns.announce(host, l.address.address, port)) }
        }
        changed(host, now.map { it.address.hostAddress!! })
    }
}
