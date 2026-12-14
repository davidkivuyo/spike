package app.protect.spike

import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Minimal DNS proxy for the spike.
 *
 * The VPN is configured with a single /32 route to its own DNS address, so the TUN
 * interface only sees DNS queries. Non-DNS traffic never enters the tunnel and needs
 * no TCP/IP stack.
 *
 * Allowed queries are forwarded to an upstream resolver through a `protect()`-ed
 * socket, which keeps the upstream traffic out of the tunnel. Blocked queries get a
 * synthetic NXDOMAIN.
 */
class DnsProxy(
    private val vpn: VpnService,
    tun: ParcelFileDescriptor,
    private val matcher: TrackerMatcher,
    private val upstream: InetAddress = InetAddress.getByName("1.1.1.1"),
    private val bypass: () -> Boolean = { false },
) {
    private val input = FileInputStream(tun.fileDescriptor)
    val inputStream: FileInputStream get() = input
    private val output = FileOutputStream(tun.fileDescriptor)
    private val writeLock = Any()

    @Volatile
    private var running = true

    fun run() {
        val buffer = ByteArray(32_767)
        while (running) {
            val length = try {
                input.read(buffer)
            } catch (e: IOException) {
                if (running) Log.w(TAG, "TUN read failed", e)
                break
            }
            if (length <= 0) continue
            try {
                handle(buffer.copyOf(length))
            } catch (e: Exception) {
                Log.w(TAG, "Dropping malformed packet", e)
            }
        }
    }

    fun stop() {
        running = false
        try { input.close() } catch (_: Exception) {}
    }

    private fun handle(packet: ByteArray) {
        if (packet.size < 28) return
        if ((u8(packet, 0) ushr 4) != 4) return // IPv4 only in the spike

        val ihl = (u8(packet, 0) and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 8) return
        if (u8(packet, 9) != 17) return // UDP

        val totalLength = u16(packet, 2)
        val frame = if (totalLength in (ihl + 8)..packet.size) {
            packet.copyOf(totalLength)
        } else {
            packet
        }

        val srcIp = frame.copyOfRange(12, 16)
        val dstIp = frame.copyOfRange(16, 20)
        val srcPort = u16(frame, ihl)
        val dstPort = u16(frame, ihl + 2)
        if (dstPort != 53) return

        val udpLength = u16(frame, ihl + 4)
        if (udpLength < 8) return
        val dnsEnd = minOf(frame.size, ihl + udpLength)
        if (dnsEnd <= ihl + 8) return

        val query = frame.copyOfRange(ihl + 8, dnsEnd)
        val question = parseQuestion(query) ?: return
        val pkg = resolvePackage(srcIp, srcPort, dstIp, dstPort)
        val rules = RulesStore.snapshot(vpn)
        val appBypassed = pkg != null && pkg in rules.bypass
        val blocked = !bypass() && !appBypassed && matcher.isBlocked(question.name, rules.allow, rules.block)

        val response = if (blocked) {
            buildNxdomain(query, question)
        } else {
            forward(query)
        }

        if (response != null) {
            // Reply from the VPN's DNS address (original destination) to the app
            // (original source), not the other way around.
            sendResponse(dstIp, 53, srcIp, srcPort, response)
            Stats.record(question.name, blocked, pkg)
        }
    }

    private fun forward(query: ByteArray): ByteArray? {
        // DoH first: encrypted, and it uses TCP/443, which is less likely to be
        // filtered than plain UDP/53 on captive or mobile networks.
        for (endpoint in DOH_ENDPOINTS) {
            doh(query, endpoint)?.let { return it }
        }
        return udp(query)
    }

    private fun doh(query: ByteArray, endpoint: String): ByteArray? {
        var connection: HttpsURLConnection? = null
        return try {
            connection = (URL(endpoint).openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4_000
                readTimeout = 4_000
                doOutput = true
                setRequestProperty("Content-Type", "application/dns-message")
                setRequestProperty("Accept", "application/dns-message")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "ProtectSpike/0.1")
            }
            connection.outputStream.use { it.write(query) }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "DoH $endpoint returned ${connection.responseCode}")
                null
            } else {
                connection.inputStream.use { it.readBytes() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "DoH $endpoint failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun udp(query: ByteArray): ByteArray? {
        val socket = DatagramSocket()
        return try {
            vpn.protect(socket)
            socket.soTimeout = 4_000
            socket.send(DatagramPacket(query, query.size, upstream, 53))

            val buffer = ByteArray(4_096)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            response.data.copyOf(response.length)
        } catch (e: Exception) {
            Stats.lastError = "Upstream DNS failed: ${e.message}"
            Log.w(TAG, "Upstream DNS failed", e)
            null
        } finally {
            socket.close()
        }
    }

    private fun buildNxdomain(query: ByteArray, question: Question): ByteArray {
        val header = query.copyOfRange(0, 12)
        header[2] = (u8(header, 2) or 0x80).toByte() // QR = response
        header[3] = 0x83.toByte()                      // RA + NXDOMAIN
        putU16(header, 4, 1)                           // QDCOUNT
        putU16(header, 6, 0)                           // ANCOUNT
        putU16(header, 8, 0)                           // NSCOUNT
        putU16(header, 10, 0)                          // ARCOUNT

        val questionBytes = query.copyOfRange(12, question.end)
        return header + questionBytes
    }

    private fun sendResponse(
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
        payload: ByteArray,
    ) {
        val totalLength = 20 + 8 + payload.size
        val packet = ByteArray(totalLength)

        packet[0] = 0x45
        putU16(packet, 2, totalLength)
        putU16(packet, 4, 0)
        putU16(packet, 6, 0x4000) // Don't fragment
        packet[8] = 64            // TTL
        packet[9] = 17            // UDP
        System.arraycopy(srcIp, 0, packet, 12, 4)
        System.arraycopy(dstIp, 0, packet, 16, 4)
        putU16(packet, 10, checksum(packet, 0, 20))

        putU16(packet, 20, srcPort)
        putU16(packet, 22, dstPort)
        putU16(packet, 24, 8 + payload.size)
        putU16(packet, 26, 0) // UDP checksum is optional for IPv4

        System.arraycopy(payload, 0, packet, 28, payload.size)

        synchronized(writeLock) {
            output.write(packet)
        }
    }

    private fun parseQuestion(message: ByteArray): Question? {
        if (message.size < 12) return null
        var position = 12
        val labels = ArrayList<String>(4)

        while (position < message.size) {
            val length = u8(message, position)
            if (length == 0) {
                position += 1
                break
            }
            if (length and 0xC0 != 0) return null // no compression in a question
            if (length > 63 || position + 1 + length > message.size) return null
            labels.add(String(message, position + 1, length, Charsets.US_ASCII))
            position += 1 + length
        }

        if (labels.isEmpty()) return null
        if (position + 4 > message.size) return null
        return Question(labels.joinToString(".").lowercase(), position + 4)
    }

    private fun checksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var index = offset
        while (index < offset + length) {
            sum += u16(data, index)
            index += 2
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private val uidPkgCache = object : LinkedHashMap<Int, String?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String?>?): Boolean = size > 128
    }

    private fun resolvePackage(srcIp: ByteArray, srcPort: Int, dstIp: ByteArray, dstPort: Int): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val uid = vpn.getSystemService(android.net.ConnectivityManager::class.java)
                .getConnectionOwnerUid(
                    android.system.OsConstants.IPPROTO_UDP,
                    java.net.InetSocketAddress(java.net.InetAddress.getByAddress(srcIp), srcPort),
                    java.net.InetSocketAddress(java.net.InetAddress.getByAddress(dstIp), dstPort),
                )
            if (uid == android.os.Process.INVALID_UID || uid < 0) return null
            synchronized(uidPkgCache) {
                if (uidPkgCache.containsKey(uid)) return uidPkgCache[uid]
                val pkg = vpn.packageManager.getPackagesForUid(uid)?.firstOrNull()
                uidPkgCache[uid] = pkg
                pkg
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun u8(data: ByteArray, offset: Int): Int = data[offset].toInt() and 0xFF

    private fun u16(data: ByteArray, offset: Int): Int =
        (u8(data, offset) shl 8) or u8(data, offset + 1)

    private fun putU16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 8).toByte()
        data[offset + 1] = value.toByte()
    }

    private data class Question(val name: String, val end: Int)

    companion object {
        private const val TAG = "DnsProxy"
        private val DOH_ENDPOINTS = listOf(
            "https://cloudflare-dns.com/dns-query",
            "https://dns.google/dns-query",
        )
    }
}
