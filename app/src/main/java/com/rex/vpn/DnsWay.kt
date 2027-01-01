package com.rex.vpn

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * The way a DNS tunnel takes out of the phone: its own UDP port and the DNS resolver. The port stays the same from one
 * connection to the next, so a mobile network keeps one entry for it. New ports each time fill its table, and then no DNS tunnel
 * connects until the phone gets a new address (airplane mode). Before an engine starts, one small question shows if the way is open.
 */
internal object DnsWay {
    enum class Reply { TUNNEL, RESOLVER, NONE }
    /** Well known resolvers, tried when none of a config's own (also well known) ones answers. */
    private val PUBLIC = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
    private val KNOWN = PUBLIC.toSet() + setOf("1.0.0.1", "8.8.4.4", "149.112.112.112", "208.67.222.222", "208.67.220.220")

    private fun host(r: String) = if (r.count { it == ':' } == 1) r.substringBefore(':') else r.substringBefore("]:").trim('[', ']')

    /** More resolvers to try for this list: only if it holds well known ones on port 53 (never for a server's own address). */
    fun more(l: List<String>): List<String> {
        if (l.isEmpty() || l.any { host(it) !in KNOWN || (it.contains(':') && it.substringAfterLast(':') != "53") }) return listOf()
        return PUBLIC.filter { p -> l.none { host(it) == p } }.map { "$it:53" }
    }

    fun newPort(): Int = (20000..59999).random()
    fun port(c: android.content.Context, tag: String): Int = Store.str(c, "dnsport$tag", "").toIntOrNull()?.takeIf { it in 1024..65535 } ?: newPort().also { keep(c, tag, it) }
    fun keep(c: android.content.Context, tag: String, port: Int) = Store.setStr(c, "dnsport$tag", port.toString())

    /** A DNS question: [type] 16 = TXT, 1 = A. */
    fun ask(id: Int, name: String, type: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        o.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (l in name.trim('.').split('.')) { val b = l.toByteArray(); o.write(b.size); o.write(b) }
        o.write(byteArrayOf(0, 0, type.toByte(), 0, 1))
        return o.toByteArray()
    }

    /** Ask [res] (ip:port) from local [port] for a name in the tunnel's domain, and for a common name. Waits [ms] at most. */
    fun probe(res: String, port: Int, domain: String, ms: Long = 2000): Reply {
        val to = InetSocketAddress(InetAddress.getByName(res.substringBeforeLast(':').trim('[', ']')), res.substringAfterLast(':').toInt())
        var got = Reply.NONE
        try { DatagramSocket(port).use { s ->
            val t0 = System.nanoTime(); val id = (1..30000).random(); var sent = 0
            val word = (1..8).map { "abcdefghijklmnopqrstuvwxyz234567".random() }.joinToString("")
            fun left(until: Long) = until - (System.nanoTime() - t0) / 1_000_000
            while (left(ms) > 0) {
                if (sent == 0 || (sent == 1 && left(ms / 2) <= 0)) {
                    sent++
                    for (q in listOf(ask(id, "$word.$domain", 16), ask(id + 1, "www.google.com", 1))) try { s.send(DatagramPacket(q, q.size, to)) } catch (e: java.io.IOException) { }
                }
                s.soTimeout = (if (sent == 1) left(ms / 2) else left(ms)).coerceAtLeast(1).toInt()
                val p = DatagramPacket(ByteArray(1500), 1500)
                try { s.receive(p) } catch (e: java.net.SocketTimeoutException) { continue }
                if (p.length < 12 || p.data[2].toInt() and 0x80 == 0) continue
                when ((p.data[0].toInt() and 255 shl 8) or (p.data[1].toInt() and 255)) { id -> return Reply.TUNNEL; id + 1 -> got = Reply.RESOLVER }
            }
        } } catch (e: java.io.IOException) { }   // the port is taken, or there is no network
        return got
    }
}
