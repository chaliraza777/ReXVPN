package com.rex.vpn

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress

/**
 * The network test through the running VPN. The app itself is kept out of its own VPN, so its tests go through the app's private
 * SOCKS door ([door], with a login) into the tunnel: TCP, UDP, and the names are asked at [dns] over TCP, through the tunnel too.
 */
class TunnelWay(private val door: Int, private val user: String, private val pass: String, private val dns: List<String>) : Way() {
    override val tunnel get() = true
    private val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    override fun look(host: String): List<InetAddress> {
        val h = host.trim('[', ']')
        if (NetTest.isIp(h)) return listOf(InetAddress.getByName(h))
        for (d in dns.ifEmpty { listOf("1.1.1.1") }) {
            var answered = false
            for (type in listOf(1, 28)) {   // IPv6 only when there is no IPv4: every question is a connection of its own
                val r = NetTest.askTcp(this, InetAddress.getByName(d), NetTest.query(h, type, 300 + type), 5000) ?: break
                answered = true
                NetTest.addresses(r).let { if (it.isNotEmpty()) return it }
            }
            if (answered) break   // it does not exist: another server says the same
        }
        throw java.net.UnknownHostException(h)
    }

    override fun tcp(): Socket = object : Socket() {
        override fun connect(a: SocketAddress, timeout: Int) {
            val to = a as InetSocketAddress
            super.connect(InetSocketAddress(here, door), if (timeout > 0) timeout else 5000)
            soTimeout = if (timeout > 0) timeout else 5000
            ToolsNet.socks5Connect(this, user, pass, to.address?.hostAddress?.substringBefore('%') ?: to.hostString, to.port)
            soTimeout = 0
        }
    }

    override fun udp(): DatagramSocket = object : DatagramSocket() {
        private var ctl: Socket? = null; private var relay: InetSocketAddress? = null; private var head = ByteArray(0)
        override fun connect(a: SocketAddress) {
            val to = a as InetSocketAddress; val s = Socket(); ctl = s
            try {
                s.connect(InetSocketAddress(here, door), 5000); s.soTimeout = 5000
                relay = InetSocketAddress(here, ToolsNet.socks5Udp(s, user, pass))
                val ip = to.address.address
                head = byteArrayOf(0, 0, 0, if (ip.size == 4) 1 else 4) + ip + byteArrayOf((to.port shr 8).toByte(), to.port.toByte())
            } catch (e: Exception) { s.close(); throw e }
        }
        override fun send(p: DatagramPacket) { val b = head + p.data.copyOfRange(p.offset, p.offset + p.length); super.send(DatagramPacket(b, b.size, relay ?: throw IOException("not connected"))) }
        override fun receive(p: DatagramPacket) {
            val b = ByteArray(65535); val q = DatagramPacket(b, b.size); super.receive(q)
            val skip = 4 + (when (b[3].toInt()) { 1 -> 4; 4 -> 16; else -> 1 + (b[4].toInt() and 255) }) + 2
            val n = (q.length - skip).coerceIn(0, p.data.size - p.offset)
            System.arraycopy(b, skip, p.data, p.offset, n); p.length = n
        }
        override fun close() { try { ctl?.close() } catch (e: Exception) { }; super.close() }
    }
}
