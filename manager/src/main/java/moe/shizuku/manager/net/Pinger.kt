package moe.shizuku.manager.net

import android.net.Network
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import java.net.InetAddress
import moe.shizuku.manager.sd.Platform

/** Sends one small ping and measures the reply. */
object Pinger {
    private const val TIMEOUT = 2_000L
    @Volatile private var viaService = false
    private var number = 0

    /**
     * [network] = the real connection. An app like an ad blocker that works as a VPN often drops pings, and answers other
     * things itself. If Android doesn't let this app go around it, the service can.
     */
    fun ping(host: String, network: Network?): Int? {
        if (!viaService) {
            runCatching { return direct(host, network) }
            viaService = true
        }
        val out = runCatching { Platform.shell("ping", "-c", "1", "-W", "2", host).second }.getOrNull() ?: run { viaService = false; return null }
        return Regex("time=([0-9.]+)").find(out)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()
    }

    /** Try the direct way again, for example after the connection changed. */
    fun reset() { viaService = false }

    /** Null = no reply. Throws if this isn't allowed here. */
    private fun direct(host: String, network: Network?): Int? {
        val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
        try {
            network?.bindSocket(fd)
            Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO, StructTimeval.fromMillis(TIMEOUT))
            number = (number + 1) and 0x7fff
            // Echo request. The system fills in the checksum and the identity
            val packet = ByteArray(40).also { it[0] = 8; it[6] = (number shr 8).toByte(); it[7] = number.toByte() }
            val start = SystemClock.elapsedRealtimeNanos()
            Os.sendto(fd, packet, 0, packet.size, 0, InetAddress.getByName(host), 0)
            val reply = ByteArray(128)
            val got = runCatching { Os.read(fd, reply, 0, reply.size) }.getOrDefault(0)
            return if (got >= 8 && reply[0].toInt() == 0) ((SystemClock.elapsedRealtimeNanos() - start) / 1_000_000).toInt() else null
        } finally {
            Os.close(fd)
        }
    }
}
