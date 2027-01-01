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

    /** What one resolver said. [len]: the longest name that got all its answers; if none did, the one with the most; 0 = no name of the tunnel did. */
    class Said(private val lens: List<Int>) {
        var any = false; val hits = IntArray(lens.size)
        val len: Int get() = (hits.indexOfFirst { it >= ROUNDS }.takeIf { it >= 0 } ?: hits.indices.maxByOrNull { hits[it] }?.takeIf { hits[it] > 0 })?.let { lens[it] } ?: 0
        val done get() = hits[0] >= ROUNDS
        val reply get() = if (len > 0) Reply.TUNNEL else if (any) Reply.RESOLVER else Reply.NONE
    }
    private const val ROUNDS = 3   // each length is asked so often: packets get lost

    /** A random name of [len] characters under [domain] that is no tunnel data (0 and 1 are not in its alphabet): the server answers at once. */
    fun name(domain: String, len: Int): String {
        val d = domain.trim('.'); var left = (len - d.length - 3).coerceAtLeast(8); val l = ArrayList<String>()
        while (left > 0) { val k = minOf(left, 60); l.add("0" + (1 until k).map { "01abcdefghijklmnopqrstuvwxyz89".random() }.joinToString("")); left -= k + 1 }
        return l.joinToString(".") + "." + d
    }

    /**
     * Ask all of [res] (ip:port) at once from local [port]: names of the tunnel's [domain] in the lengths [lens] (longest first), and a common
     * name. Ends when all answered every question with the longest, soon after the first one did, or after [ms].
     */
    fun probe(res: List<String>, port: Int, domain: String, lens: List<Int> = LENS, type: Int = 16, ms: Long = 2000, grace: Long = 400): List<Said> {
        val said = res.map { Said(lens) }
        val to = res.map { InetSocketAddress(InetAddress.getByName(it.substringBeforeLast(':').trim('[', ']')), it.substringAfterLast(':').toInt()) }
        try { DatagramSocket(port).use { s ->
            val t0 = System.nanoTime(); fun now() = (System.nanoTime() - t0) / 1_000_000
            val step = lens.size * ROUNDS + 1; val base = (1..30000).random(); var sent = 0; var end = ms; val seen = HashSet<Int>()
            while (now() < end) {
                if (sent == 0 || sent == 1 && now() >= ms / 2) {
                    sent++
                    for ((i, a) in to.withIndex()) if (!said[i].done) for (k in 0 until step) {
                        val q = if (k < step - 1) ask(base + i * step + k, name(domain, lens[k / ROUNDS]), type) else ask(base + i * step + k, "www.google.com", 1)
                        try { s.send(DatagramPacket(q, q.size, a)) } catch (e: java.io.IOException) { }
                    }
                }
                s.soTimeout = ((if (sent == 1) minOf(end, ms / 2) else end) - now()).coerceAtLeast(1).toInt()
                val p = DatagramPacket(ByteArray(1500), 1500)
                try { s.receive(p) } catch (e: java.net.SocketTimeoutException) { continue }
                if (p.length < 12 || p.data[2].toInt() and 0x80 == 0) continue
                val id = ((p.data[0].toInt() and 255 shl 8) or (p.data[1].toInt() and 255)) - base
                if (id < 0 || id >= step * res.size) continue
                val x = said[id / step]; val k = id % step; x.any = true
                if (k < step - 1 && seen.add(id)) x.hits[k / ROUNDS]++
                if (said.all { it.done }) break
                if (x.done) end = minOf(end, now() + grace)
            }
        } } catch (e: java.io.IOException) { }   // the port is taken, or there is no network
        return said
    }

    /** Query lengths, longest first: 200 is the fastest, some networks and resolvers drop long names. */
    val LENS = listOf(200, 150, 101)
}
