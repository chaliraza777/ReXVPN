package com.rex.vpn

import android.content.Context
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SSH (WS/TLS/PROXY): plain SSH and every WS / TLS / HTTP-proxy combination.
 *
 * One layered socket feeds JSch: [HTTP proxy CONNECT] -> [TLS] -> [WebSocket upgrade + framing] -> SSH.
 * The SSH session then gives Xray a local SOCKS5 port, exactly like SSH over a DNS tunnel.
 * This app is excluded from its own VPN, so these sockets go out directly.
 */
object SshTransport {
    /** Payload template placeholders, HTTP Injector style. */
    fun expandPayload(template: String, host: String, port: Int, proxyHost: String, proxyPort: Int): String = template
        .replace("[proxy_host_port]", "$proxyHost:$proxyPort")
        .replace("[proxy_host]", proxyHost)
        .replace("[proxy_port]", proxyPort.toString())
        .replace("[host_port]", "$host:$port")
        .replace("[protocol]", "HTTP/1.1")
        .replace("[method]", "GET")
        .replace("[host]", host)
        .replace("[port]", port.toString())
        .replace("[crlf]", "\r\n").replace("[cr]", "\r").replace("[lf]", "\n")
        .replace("[split]", "")

    /** OpenSSH-style host-key fingerprint: SHA256:<base64 of the SHA-256 of the key blob, no padding>. */
    fun fingerprint(key: ByteArray): String =
        "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

    /** Does a response status line match the expected one (e.g. "200 Connection established")?
     *  Empty expectation = any of [defaults]. Only the numeric code is compared; the expected
     *  text may be a bare code, "200 Connection established" or a full "HTTP/1.1 200 ..." line. */
    fun statusMatches(statusLine: String, want: String, defaults: Set<Int> = setOf(101, 200)): Boolean {
        val code = Regex("\\b(\\d{3})\\b").find(statusLine)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        val w = Regex("\\b(\\d{3})\\b").find(want)?.groupValues?.get(1)?.toIntOrNull()
        return if (w != null) code == w else code in defaults
    }

    /** Canonical host-key fingerprint: accept a missing "SHA256:" prefix and "=" padding. */
    fun normalizeFingerprint(fp: String): String {
        val t = fp.trim().trimEnd('=')
        return if (t.isEmpty() || t.startsWith("SHA256:")) t else "SHA256:$t"
    }

    /**
     * Read HTTP response headers byte by byte (nothing after them is consumed), accepting
     * CRLF, LF-only and mixed line endings (some proxies/injectors answer with "\n\n").
     * Returns the status line.
     */
    fun readHttpHeaders(inp: InputStream): String {
        val sb = StringBuilder()
        var lineEmpty = true   // at the start of a line, nothing but a possible CR seen yet
        while (sb.length < 65536) {
            val v = inp.read()
            if (v < 0) throw IOException("Connection closed during handshake")
            val ch = v.toChar()
            sb.append(ch)
            when (ch) {
                '\n' -> { if (lineEmpty) break; lineEmpty = true }
                '\r' -> {}
                else -> lineEmpty = false
            }
        }
        return sb.lineSequence().firstOrNull()?.trimEnd('\r') ?: ""
    }

    /** host:port with IPv6 literals bracketed, for CONNECT targets and Host headers. */
    fun hostPort(host: String, port: Int): String =
        (if (host.contains(':') && !host.startsWith("[")) "[$host]" else host) + ":" + port
}

/**
 * Host-key pinning: the first key seen for a server is pinned (and its fingerprint logged);
 * a different key later refuses the connection. A fingerprint in the config (hk=) wins over the stored pin.
 */
class PinningHostKeyRepository(
    private val c: Context,
    private val id: String,
    private val expected: String,
    private val quiet: Boolean = false,
) : HostKeyRepository {
    override fun check(host: String?, key: ByteArray?): Int {
        if (key == null) return HostKeyRepository.CHANGED
        val fp = SshTransport.fingerprint(key)
        val want = SshTransport.normalizeFingerprint(expected.ifEmpty { Store.str(c, "ssh_hk_$id", "") })
        if (want.isEmpty()) {
            Store.setStr(c, "ssh_hk_$id", fp)
            if (!quiet) Core.log("SSH host key pinned on first use: $fp (check it against your server)")
            return HostKeyRepository.OK
        }
        if (want == fp) return HostKeyRepository.OK
        if (!quiet) Core.log("SSH host key CHANGED for $id: pinned $want, server sent $fp — refusing")
        return HostKeyRepository.CHANGED
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getHostKey(): Array<HostKey> = arrayOf()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = arrayOf()
    override fun getKnownHostsRepositoryID(): String = "rexvpn-pin-$id"
}

/**
 * A socket whose streams are the layered (proxy/TLS/WS) streams, not the raw TCP streams.
 * [timeoutSock] is the socket that owns the read timeout: the TLS socket when there is one
 * (its timeout is separate from the raw socket's, so delegating only to [under] would leave
 * the 30 s handshake timeout armed on the TLS layer for the whole SSH session).
 */
private class LayeredSocket(
    private val under: Socket,
    private val inp: InputStream,
    private val out: OutputStream,
    private val timeoutSock: Socket = under,
) : Socket() {
    override fun getInputStream(): InputStream = inp
    override fun getOutputStream(): OutputStream = out
    override fun close() { try { out.close() } catch (e: Exception) {}; under.close() }
    override fun shutdownInput() = under.shutdownInput()
    override fun shutdownOutput() = under.shutdownOutput()
    override fun setSoTimeout(timeout: Int) { timeoutSock.soTimeout = timeout; if (timeoutSock !== under) under.soTimeout = timeout }
    override fun getSoTimeout(): Int = timeoutSock.soTimeout
    override fun setTcpNoDelay(on: Boolean) { under.tcpNoDelay = on }
    override fun getTcpNoDelay(): Boolean = under.tcpNoDelay
    override fun setKeepAlive(on: Boolean) { under.keepAlive = on }
    override fun getKeepAlive(): Boolean = under.keepAlive
    override fun setSoLinger(on: Boolean, linger: Int) = under.setSoLinger(on, linger)
    override fun getSoLinger(): Int = under.soLinger
    override fun setSendBufferSize(size: Int) { under.sendBufferSize = size }
    override fun getSendBufferSize(): Int = under.sendBufferSize
    override fun setReceiveBufferSize(size: Int) { under.receiveBufferSize = size }
    override fun getReceiveBufferSize(): Int = under.receiveBufferSize
    override fun isConnected(): Boolean = under.isConnected
    override fun isClosed(): Boolean = under.isClosed
    override fun getInetAddress(): InetAddress? = under.inetAddress
    override fun getPort(): Int = under.port
    override fun getLocalAddress(): InetAddress? = under.localAddress
    override fun getLocalPort(): Int = under.localPort
}

/** WebSocket binary framing (client frames masked, as RFC 6455 requires). */
private class WsOutputStream(private val out: OutputStream) : OutputStream() {
    private val rnd = SecureRandom()
    @Synchronized override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    @Synchronized override fun write(buf: ByteArray, off: Int, len: Int) {
        var o = off; var left = len
        while (left > 0) {
            val n = minOf(left, 65536)
            frame(2, buf, o, n)
            o += n; left -= n
        }
        out.flush()
    }

    @Synchronized fun pong(payload: ByteArray) { frame(10, payload, 0, payload.size); out.flush() }

    private fun frame(opcode: Int, buf: ByteArray, off: Int, len: Int) {
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        val head = java.io.ByteArrayOutputStream()
        head.write(0x80 or opcode)
        when {
            len < 126 -> head.write(0x80 or len)
            len <= 0xFFFF -> { head.write(0x80 or 126); head.write(len shr 8); head.write(len) }
            else -> { head.write(0x80 or 127); for (i in 7 downTo 0) head.write((len.toLong() shr (8 * i)).toInt()) }
        }
        head.write(mask)
        out.write(head.toByteArray())
        val masked = ByteArray(len) { (buf[off + it].toInt() xor mask[it % 4].toInt()).toByte() }
        out.write(masked)
    }

    override fun flush() = out.flush()
    override fun close() {
        try { synchronized(this) { frame(8, ByteArray(0), 0, 0) }; out.flush() } catch (e: Exception) {}
        out.close()
    }
}

private class WsInputStream(private val inp: InputStream, private val onPing: (ByteArray) -> Unit) : InputStream() {
    private var buf = ByteArray(0)
    private var pos = 0
    private var eof = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun available(): Int = buf.size - pos

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (pos >= buf.size) {
            if (eof) return -1
            if (!nextFrame()) { eof = true; return -1 }
        }
        val n = minOf(len, buf.size - pos)
        System.arraycopy(buf, pos, b, off, n)
        pos += n
        return n
    }

    /** Read one frame; true if it carried data. Ping is answered, close/EOF returns false. */
    private fun nextFrame(): Boolean {
        while (true) {
            val b0 = inp.read(); if (b0 < 0) return false
            val b1 = inp.read(); if (b1 < 0) return false
            val opcode = b0 and 0x0F
            val masked = b1 and 0x80 != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((readByte() shl 8) or readByte()).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or readByte().toLong() } }
            if (len < 0 || len > 16 * 1024 * 1024) throw IOException("WebSocket frame too large")
            val mask = if (masked) ByteArray(4).also { readFull(it) } else null
            val data = ByteArray(len.toInt()).also { readFull(it) }
            if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                0, 1, 2 -> { buf = data; pos = 0; if (data.isNotEmpty()) return true }
                8 -> return false
                9 -> try { onPing(data) } catch (e: Exception) {}
                10 -> {}
                else -> throw IOException("WebSocket opcode $opcode")
            }
        }
    }

    private fun readByte(): Int { val v = inp.read(); if (v < 0) throw IOException("WebSocket EOF"); return v }
    private fun readFull(b: ByteArray) {
        var o = 0
        while (o < b.size) { val k = inp.read(b, o, b.size - o); if (k < 0) throw IOException("WebSocket EOF"); o += k }
    }
}

/** Builds the layered socket for one SSH mode. JSch calls this instead of opening TCP itself. */
class LayeredSocketFactory(private val n: Node, private val quiet: Boolean = false) : SocketFactory {
    override fun createSocket(host: String, port: Int): Socket {
        val mode = n.sshMode
        val viaProxy = mode in Node.SSH_PROXY_MODES
        val useTls = mode in Node.SSH_TLS_MODES
        val useWs = mode in Node.SSH_WS_MODES
        val connectHost = if (viaProxy) n.proxyHost else n.addr
        val connectPort = if (viaProxy) n.proxyPort else n.port
        if (connectHost.isEmpty()) throw IOException(if (viaProxy) "Proxy host is empty" else "Server address is empty")
        val raw = Socket()
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(InetAddress.getByName(connectHost), connectPort), 20000)
        raw.soTimeout = 30000
        try {
            var inp: InputStream = raw.getInputStream()
            var out: OutputStream = raw.getOutputStream()
            if (viaProxy) {
                if (mode == "proxy" && n.payload.isNotEmpty()) {
                    sendPayload(inp, out, setOf(200), "Proxy payload")
                } else {
                    val target = SshTransport.hostPort(n.addr, n.port)
                    val req = "CONNECT $target HTTP/1.1\r\nHost: $target\r\nProxy-Connection: Keep-Alive\r\n\r\n"
                    out.write(req.toByteArray(Charsets.UTF_8)); out.flush()
                    val status = readHeaders(inp)
                    if (!SshTransport.statusMatches(status, "", setOf(200)))
                        throw IOException("Proxy CONNECT failed: " + status.take(80))
                }
            }
            if (useTls) {
                val sni = n.sni.ifEmpty { n.host.ifEmpty { n.addr } }
                val ctx = if (n.insecure) {
                    if (!quiet) Core.log("SSH TLS: certificate verification OFF (insecure=1) for ${n.addr}")
                    SSLContext.getInstance("TLS").apply {
                        init(null, arrayOf<TrustManager>(object : X509TrustManager {
                            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                        }), null)
                    }
                } else SSLContext.getDefault()
                // Peer host = the SNI name as entered (free-form, any domain), so the
                // certificate is verified against the SNI host, NetMod / HTTP Custom style.
                val tls = ctx.socketFactory.createSocket(raw, sni.ifEmpty { n.addr }, n.port, true) as SSLSocket
                val params = tls.sslParameters
                if (sni.isNotEmpty() && !sni.all { it.isDigit() || it == '.' }) params.serverNames = listOf(SNIHostName(sni))
                if (!n.insecure) params.endpointIdentificationAlgorithm = "HTTPS"
                if (useWs && android.os.Build.VERSION.SDK_INT >= 29) params.applicationProtocols = arrayOf("http/1.1")
                tls.sslParameters = params
                tls.soTimeout = 30000
                tls.startHandshake()
                if (n.pcs.isNotEmpty()) {
                    val cert = tls.session.peerCertificates.firstOrNull() as? X509Certificate
                    val sha = cert?.let { MessageDigest.getInstance("SHA-256").digest(it.encoded).joinToString("") { b -> "%02x".format(b) } } ?: ""
                    if (sha != n.pcs.replace(":", "").lowercase()) throw IOException("TLS certificate pin mismatch")
                }
                inp = tls.inputStream; out = tls.outputStream
                return finish(raw, inp, out, useWs, tls)
            }
            return finish(raw, inp, out, useWs)
        } catch (e: Exception) {
            try { raw.close() } catch (x: Exception) {}
            throw if (e is IOException) e else IOException(e.message ?: "connect failed")
        }
    }

    private fun finish(raw: Socket, inp0: InputStream, out0: OutputStream, useWs: Boolean, tls: Socket? = null): Socket {
        var inp = inp0; var out = out0
        if (useWs) {
            val path = n.path.ifEmpty { "/" }
            val hostHeader = n.host.ifEmpty {
                if (n.port == 80 || n.port == 443) (if (n.addr.contains(':') && !n.addr.startsWith("[")) "[${n.addr}]" else n.addr)
                else SshTransport.hostPort(n.addr, n.port)
            }
            if (n.payload.isNotEmpty()) {
                sendPayload(inp, out, setOf(101, 200), "WebSocket payload")
            } else {
                val key = java.util.Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
                val req = "GET $path HTTP/1.1\r\nHost: $hostHeader\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nUser-Agent: ReXVPN\r\n\r\n"
                out.write(req.toByteArray(Charsets.UTF_8)); out.flush()
                val status = readHeaders(inp)
                if (!SshTransport.statusMatches(status, n.respStatus)) throw IOException("WebSocket upgrade failed: " + status.take(80))
            }
            if (!n.wsRaw) {
                val wsOut = WsOutputStream(out)
                inp = WsInputStream(inp) { p -> wsOut.pong(p) }
                out = wsOut
            }
        }
        if (!useWs && n.payload.isNotEmpty() && n.sshMode != "proxy") {
            // Plain SSH / SSH TLS / SSH Proxy TLS with a payload: send it (inside TLS if
            // there is any) and read the response before the SSH banner starts.
            sendPayload(inp, out, setOf(101, 200), "Payload")
        }
        raw.soTimeout = 0
        tls?.soTimeout = 0   // disarm the handshake timeout on the TLS layer too
        return LayeredSocket(raw, inp, out, tls ?: raw)
    }

    /**
     * Send the custom payload and check the response status.
     * post_request: whole payload, then read the response.
     * pre_request: with [split], read the response between the two payload parts, then send the rest.
     */
    private fun sendPayload(inp: InputStream, out: OutputStream, defaults: Set<Int>, what: String) {
        fun expand(t: String) = SshTransport.expandPayload(t, n.addr, n.port, n.proxyHost, n.proxyPort)
        fun check() {
            val status = readHeaders(inp)
            if (!SshTransport.statusMatches(status, n.respStatus, defaults))
                throw IOException(what + " failed: " + status.take(80) +
                    if (n.respStatus.isNotEmpty()) " (expected " + n.respStatus + ")" else "")
            if (!quiet) Core.log(what + " response: " + status.take(60))
        }
        if (n.respPos == "pre_request" && n.payload.contains("[split]")) {
            val parts = n.payload.split("[split]")
            out.write(expand(parts[0]).toByteArray(Charsets.UTF_8)); out.flush()
            check()
            out.write(expand(parts.drop(1).joinToString("")).toByteArray(Charsets.UTF_8)); out.flush()
        } else {
            out.write(expand(n.payload).toByteArray(Charsets.UTF_8)); out.flush()
            check()
        }
    }

    private fun readHeaders(inp: InputStream): String = SshTransport.readHttpHeaders(inp)

    override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
    override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
}

/** Local SOCKS5 (no auth, CONNECT only) where each connection is one SSH direct-tcpip channel. Shared by all SSH engines. */
class SshSocks(private val session: () -> Session?) {
    private var server: ServerSocket? = null
    @Volatile private var running = false
    var port = 0
        private set

    fun start() {
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        running = true
        Thread {
            while (running) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                Thread { client(s) }.start()
            }
        }.start()
    }

    fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) {}
        server = null
    }

    private fun client(s: Socket) {
        try {
            s.tcpNoDelay = true
            val i = s.getInputStream(); val o = s.getOutputStream()
            if (i.read() != 5) { s.close(); return }
            val nm = i.read(); if (nm < 0) { s.close(); return }; repeat(nm) { i.read() }
            o.write(byteArrayOf(5, 0)); o.flush()
            if (i.read() != 5) { s.close(); return }
            val cmd = i.read(); i.read()
            val host = when (i.read()) {
                1 -> ByteArray(4).also { readFull(i, it) }.joinToString(".") { (it.toInt() and 255).toString() }
                3 -> { val len = i.read(); if (len <= 0) { s.close(); return }
                    String(ByteArray(len).also { readFull(i, it) }, Charsets.UTF_8) }
                4 -> InetAddress.getByAddress(ByteArray(16).also { readFull(i, it) }).hostAddress ?: ""
                else -> { s.close(); return }
            }
            val pHi = i.read(); val pLo = i.read()
            if (pHi < 0 || pLo < 0) { s.close(); return }
            val port = (pHi shl 8) or pLo
            fun reply(code: Int) { try { o.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)); o.flush() } catch (e: Exception) {} }
            if (cmd != 1) { reply(7); s.close(); return }
            val ses = session() ?: run { reply(1); s.close(); return }
            val ch = ses.openChannel("direct-tcpip") as ChannelDirectTCPIP
            bigWindow(ch)
            ch.setHost(host)
            ch.setPort(port)
            val ci = ch.inputStream
            val co = ch.outputStream
            try { ch.connect(20000) } catch (e: Exception) { reply(5); throw e }
            o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
            val t = Thread { pump(ci, o); try { s.shutdownOutput() } catch (e: Exception) {} }
            t.start()
            pump(i, co)
            try { co.close() } catch (e: Exception) {}
            t.join(30000)
            ch.disconnect()
        } catch (e: Exception) {
        } finally { try { s.close() } catch (e: Exception) {} }
    }

    /** JSch's default 128 KB channel window caps throughput on high-latency links; 4 MB / 32 KB packets fix that. */
    private fun bigWindow(ch: com.jcraft.jsch.Channel) {
        try {
            val k = com.jcraft.jsch.Channel::class.java
            fun call(m: String, v: Int) = k.getDeclaredMethod(m, Int::class.javaPrimitiveType).also { it.isAccessible = true }.invoke(ch, v)
            call("setLocalWindowSizeMax", 4 shl 20)
            call("setLocalWindowSize", 4 shl 20)
            call("setLocalPacketSize", 0x8000)
        } catch (e: Throwable) {}
    }

    private fun pump(a: InputStream, b: OutputStream) {
        val buf = ByteArray(65536)
        try {
            while (true) {
                val k = a.read(buf)
                if (k < 0) break
                b.write(buf, 0, k)
                b.flush()
            }
        } catch (e: Exception) {}
    }

    private fun readFull(i: InputStream, b: ByteArray) {
        var o = 0
        while (o < b.size) { val k = i.read(b, o, b.size - o); if (k < 0) throw IOException("eof"); o += k }
    }
}

/**
 * Answers keyboard-interactive prompts with the config password. Without a UserInfo JSch
 * cannot do keyboard-interactive at all, and servers that offer only that method (PAM-backed
 * OpenSSH, some panels) would reject a correct password.
 */
class PasswordUserInfo(private val pw: String) : UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
    override fun getPassword(): String = pw
    override fun promptPassword(message: String?): Boolean = true
    override fun promptPassphrase(message: String?): Boolean = false
    override fun getPassphrase(): String? = null
    override fun promptYesNo(message: String?): Boolean = false
    override fun showMessage(message: String?) {}
    override fun promptKeyboardInteractive(
        destination: String?, name: String?, instruction: String?,
        prompt: Array<out String>?, echo: BooleanArray?,
    ): Array<String> = Array(prompt?.size ?: 0) { pw }
}

/** One SSH session over the layered socket, exposed to Xray as a local SOCKS5 port. */
class SshHelper(private val c: Context, private val n: Node, private val quiet: Boolean = false) : Helper {
    private var session: Session? = null
    private var socks: SshSocks? = null
    @Volatile private var running = false
    @Volatile private var dead = false
    override var port = 0
        private set
    override val alive: Boolean get() = running && session?.isConnected == true

    override fun start() {
        val user = n.id.substringBefore(':')
        val pw = n.id.substringAfter(':', "")
        if (user.isEmpty() || pw.isEmpty()) throw Exception("SSH username:password is missing")
        if (n.sshMode in Node.SSH_PROXY_MODES && n.proxyHost.isEmpty()) throw Exception("Proxy host is missing")
        val label = Node.SSH_MODES[n.sshMode] ?: "SSH"
        if (!quiet) Core.log(label + " · " + n.addr + ":" + n.port +
            (if (n.sshMode in Node.SSH_PROXY_MODES) " via proxy " + n.proxyHost + ":" + n.proxyPort else "") +
            (if (n.sshMode in Node.SSH_WS_MODES) " · " + n.path.ifEmpty { "/" } else ""))
        val jsch = JSch()
        jsch.hostKeyRepository = PinningHostKeyRepository(c, n.addr + ":" + n.port + ":" + user, n.hostKey, quiet)
        val ses = jsch.getSession(user, n.addr, n.port)
        ses.setPassword(pw)
        ses.userInfo = PasswordUserInfo(pw)
        ses.setSocketFactory(LayeredSocketFactory(n, quiet))
        ses.setConfig("StrictHostKeyChecking", "yes")
        ses.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        ses.setConfig("compression.s2c", "none")
        ses.setConfig("compression.c2s", "none")
        val ciph = "aes128-gcm@openssh.com,aes256-gcm@openssh.com,aes128-ctr,chacha20-poly1305@openssh.com,aes256-ctr"
        ses.setConfig("cipher.s2c", ciph); ses.setConfig("cipher.c2s", ciph)
        ses.setServerAliveInterval(20000)
        ses.setServerAliveCountMax(4)
        session = ses   // before connect, so stop() can interrupt a login still in progress
        try { ses.connect(45000) } catch (e: Exception) { session = null; throw Exception(label + " login: " + (e.message ?: "failed")) }
        if (dead) { ses.disconnect(); throw Exception("stopped") }
        if (!quiet) Core.log("SSH login OK · $user ($label)")
        val ss = SshSocks { session }
        ss.start()
        socks = ss
        port = ss.port
        running = true
    }

    override fun stop() {
        dead = true
        running = false
        try { socks?.stop() } catch (e: Exception) {}
        try { session?.disconnect() } catch (e: Exception) {}
        session = null
    }
}
